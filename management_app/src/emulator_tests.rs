//! Integration tests of the manager and the app together, on an Android emulator.
//!
//! The manager changes the library over adb, then the app's instrumented test
//! `ManagerInteropTest` (app/src/androidTest) checks what the app sees, makes changes of its
//! own, and the manager checks those. Both sides use their real code: the manager's `Adb` and
//! sidecar handling, the app's `LibraryRepository`.
//!
//! Needs the debug app and its test APK installed and opened once. `tools/integration-tests.sh`
//! (or `.ps1`) does that and runs these. By hand:
//!
//! ```sh
//! ./gradlew installDebug installDebugAndroidTest
//! CAVING_TEST_SERIAL=emulator-5554 cargo test emulator_ -- --ignored --test-threads=1
//! ```
//!
//! They refuse to run on anything but an emulator (`emulator-…` serial) unless
//! `CAVING_TEST_ALLOW_PHONE=1`, because they write to the app's library.
//!
//! `emulator_cloud_sync_end_to_end` also needs an S3 server: set `CAVING_S3_TEST` (the JSON
//! from `tools/garage-test-server.sh start`), or it's skipped.

use crate::adb::{find_adb, Adb};
use crate::library::Library;
use crate::sidecar::{self, Route, Scale, Sidecar, TopoMark};
use std::path::PathBuf;
use std::process::Command;

/// Must match `BASE` and `NOTE` in ManagerInteropTest.kt.
const BASE: &str = "__interop";
const NOTE: &str = "# Trip\n\nWritten on the phone.\n";
const RUNNER: &str = "com.caving.app.test/androidx.test.runner.AndroidJUnitRunner";

/// The emulator to test on, from `CAVING_TEST_SERIAL`.
fn serial() -> String {
    let serial = std::env::var("CAVING_TEST_SERIAL")
        .expect("set CAVING_TEST_SERIAL to the emulator's serial (see `adb devices`), e.g. emulator-5554");
    let allow_phone = std::env::var("CAVING_TEST_ALLOW_PHONE").is_ok_and(|v| v == "1");
    assert!(
        serial.starts_with("emulator-") || allow_phone,
        "{serial} isn't an emulator. These tests change the app's library; set CAVING_TEST_ALLOW_PHONE=1 to run them on a phone anyway."
    );
    serial
}

/// Runs one test method of ManagerInteropTest in the app and fails with its output if it fails.
fn run_app_test(serial: &str, method: &str) {
    run_instrumented(serial, "ManagerInteropTest", method, "interop");
}

/// Runs `class#method` from the app's instrumented tests, with the instrumentation argument
/// `flag=1` (the tests that are only for this file skip themselves without it).
fn run_instrumented(serial: &str, class: &str, method: &str, flag: &str) {
    // -r gives per-test status codes: 1 started, 0 passed, -2 failed, -3 ignored, -4 skipped
    // (assumption). A skipped test still ends "OK (1 test)", so check that it really passed.
    let out = Command::new(find_adb())
        .args(["-s", serial, "shell", "am", "instrument", "-w", "-r", "-e", flag, "1", "-e", "class"])
        .arg(format!("com.caving.app.{class}#{method}"))
        .arg(RUNNER)
        .output()
        .expect("couldn't run adb");
    let text = String::from_utf8_lossy(&out.stdout);
    let codes: Vec<&str> = text.lines().filter_map(|l| l.trim().strip_prefix("INSTRUMENTATION_STATUS_CODE: ")).collect();
    assert!(
        out.status.success() && codes == ["1", "0"],
        "the app's {method} didn't pass (status codes {codes:?}; is the test APK installed? \
         ./gradlew installDebugAndroidTest):\n{text}"
    );
}

/// A local copy of the "Example Pot" folder to upload.
fn local_fixture() -> PathBuf {
    let dir = std::env::temp_dir().join(format!("caving_interop_{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    let cave = dir.join("Example Pot");
    std::fs::create_dir_all(cave.join("Topos")).unwrap();
    std::fs::write(cave.join("survey.png"), b"not really a png").unwrap();
    std::fs::write(cave.join("Topos").join("Entrance Pitch.pdf"), b"not really a pdf").unwrap();
    std::fs::write(cave.join("Route description.md"), "# Example Pot\n").unwrap();
    dir
}

#[test]
#[ignore = "needs an emulator: see the module docs"]
fn emulator_manager_and_app_share_the_library() {
    let serial = serial();
    let adb = Adb::new(Some(serial.clone()));
    let cave = format!("{BASE}/Example Pot");
    let topos = format!("{cave}/Topos");
    let moved = format!("{BASE}/Moved");

    // Start clean.
    let _ = adb.delete("", BASE);
    adb.make_dir("", BASE).expect("couldn't reach the app's library: install the app and open it once");

    // 1. The manager uploads, marks, places a topo and a route, moves and renames.
    let local = local_fixture();
    assert_eq!(adb.upload(&[local.join("Example Pot")], BASE, &mut |_| {}).unwrap(), 1);
    adb.set_types(&cave, &["survey.png".into()], Some("survey")).unwrap();
    adb.set_types(&topos, &["Entrance Pitch.pdf".into()], Some("topo")).unwrap();
    let mut side = Sidecar::new("survey.png");
    side.topos.push(TopoMark { file: "Topos/Entrance Pitch.pdf".into(), label: "Entrance Pitch".into(), x: 0.25, y: 0.5, page: None });
    side.routes.push(Route {
        name: "To the sump".into(),
        colour: "#1e88e5".into(),
        points: vec![[0.1, 0.1], [0.5, 0.5], [0.9, 0.2]],
        page: None,
    });
    side.scale = Some(Scale { x1: 0.1, y1: 0.9, x2: 0.4, y2: 0.9, metres: 100.0, page: None });
    adb.write_text(&cave, "survey.toml", &sidecar::to_toml(&side).unwrap()).unwrap();
    adb.make_dir(BASE, "Moved").unwrap();
    adb.move_to(&cave, "survey.png", &moved).unwrap();
    adb.rename(&cave, "Route description.md", "Route.md").unwrap();

    // 2. The app sees all of that, then makes changes of its own.
    run_app_test(&serial, "seesTheManagersChanges");
    run_app_test(&serial, "makesChangesForTheManager");

    // 3. The manager sees the app's changes.
    let from_app = format!("{BASE}/From app");
    let names: Vec<String> = adb.list(&from_app).unwrap().into_iter().map(|e| e.name).collect();
    assert!(names.contains(&"Trip note.md".to_string()) && names.contains(&"Route.md".to_string()), "{names:?}");
    assert_eq!(adb.read_text(&from_app, "Trip note.md").unwrap().as_deref(), Some(NOTE));
    assert_eq!(adb.read_types(&topos).unwrap(), [("Entrance Pitch.pdf".to_string(), "route".to_string())]);

    let side = sidecar::parse(&adb.read_text(&moved, "survey.toml").unwrap().expect("sidecar")).unwrap();
    assert_eq!(side.document, "survey.png");
    let routes: Vec<&str> = side.routes.iter().map(|r| r.name.as_str()).collect();
    assert_eq!(routes, ["To the sump", "Drawn on phone"]);
    assert_eq!(side.routes[1].colour, "#43a047");
    assert_eq!(side.topos.len(), 1, "the app kept the manager's topo");
    assert_eq!(side.topos[0].file, "../Example Pot/Topos/Entrance Pitch.pdf");
    assert_eq!(side.scale.as_ref().map(|s| s.metres), Some(100.0), "and its scale");

    adb.delete("", BASE).unwrap();
    let _ = std::fs::remove_dir_all(local);
}

#[test]
#[ignore = "needs an emulator: see the module docs"]
fn emulator_downloads_what_it_uploaded() {
    let serial = serial();
    let adb = Adb::new(Some(serial));
    let dir = "__interop_files";
    let _ = adb.delete("", dir);
    adb.make_dir("", dir).expect("couldn't reach the app's library: install the app and open it once");

    // Awkward names, a nested folder, and a file big enough to need several adb transfers.
    let local = std::env::temp_dir().join(format!("caving_interop_files_{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&local);
    std::fs::create_dir_all(local.join("Sub folder (2)")).unwrap();
    let big: Vec<u8> = (0..3_000_000u32).map(|i| (i % 251) as u8).collect();
    std::fs::write(local.join("Sub folder (2)").join("big scan.jpg"), &big).unwrap();
    std::fs::write(local.join("it's & ü.md"), "quotes, ampersands and accents\n").unwrap();
    let uploaded = adb.upload(&[local.join("Sub folder (2)"), local.join("it's & ü.md")], dir, &mut |_| {}).unwrap();
    assert_eq!(uploaded, 2);

    let names: Vec<String> = adb.list(dir).unwrap().into_iter().map(|e| e.name).collect();
    assert_eq!(names, ["Sub folder (2)", "it's & ü.md"]);
    let listed = adb.list(&format!("{dir}/Sub folder (2)")).unwrap();
    assert_eq!(listed[0].size, big.len() as u64);

    let out = local.join("downloaded");
    std::fs::create_dir_all(&out).unwrap();
    assert_eq!(adb.download(dir, &names, &out).unwrap(), 2);
    assert_eq!(std::fs::read(out.join("Sub folder (2)").join("big scan.jpg")).unwrap(), big);
    assert_eq!(std::fs::read_to_string(out.join("it's & ü.md")).unwrap(), "quotes, ampersands and accents\n");

    adb.delete("", dir).unwrap();
    let _ = std::fs::remove_dir_all(local);
}

/// The whole cloud path, with a real S3 server: the manager fills the cloud library and sends
/// its settings to the phone ("Send to phone"), the app syncs through its UI and sees all of it,
/// changes things and syncs again, and the manager sees the app's changes in the cloud.
#[test]
#[ignore = "needs an emulator and an S3 server: see the module docs"]
fn emulator_cloud_sync_end_to_end() {
    let Ok(spec) = std::env::var("CAVING_S3_TEST") else {
        eprintln!("CAVING_S3_TEST isn't set: skipping the cloud sync test");
        return;
    };
    let serial = serial();
    let adb = Adb::new(Some(serial.clone()));
    let mut cfg: crate::s3::Config = serde_json::from_str(&spec).expect("CAVING_S3_TEST is the manager's JSON");
    cfg.prefix = format!("caving-e2e-{}", std::process::id());
    let cloud = crate::cloud::CloudLibrary::new(&cfg).unwrap();

    // The emulator reaches the computer's server at the same address, through adb.
    let port = cfg.endpoint.rsplit(':').next().and_then(|p| p.trim_end_matches('/').parse::<u16>().ok()).unwrap_or(80);
    let reverse = |args: &[&str]| Command::new(find_adb()).args(["-s", &serial, "reverse"]).args(args).output();
    assert!(reverse(&[&format!("tcp:{port}"), &format!("tcp:{port}")]).unwrap().status.success(), "adb reverse failed");

    // 1. The manager fills the cloud library, then sends the settings to the phone.
    let local = std::env::temp_dir().join(format!("caving_e2e_{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&local);
    let cave = local.join("Example Pot");
    std::fs::create_dir_all(cave.join("Topos")).unwrap();
    std::fs::write(cave.join("survey.png"), b"not really a png").unwrap();
    std::fs::write(cave.join("Route guide.pdf"), b"not really a pdf").unwrap();
    std::fs::write(cave.join("Old notes.md"), "# Old\n").unwrap();
    std::fs::write(cave.join("Topos").join("Entrance Pitch.pdf"), b"not really a pdf").unwrap();
    assert_eq!(cloud.upload(&[cave.clone()], "", &mut |_| {}).unwrap(), 1);
    cloud.set_types("Example Pot", &["survey.png".into()], Some("survey")).unwrap();
    cloud.set_types("Example Pot/Topos", &["Entrance Pitch.pdf".into()], Some("topo")).unwrap();
    let mut side = Sidecar::new("survey.png");
    side.topos.push(TopoMark { file: "Topos/Entrance Pitch.pdf".into(), label: "Entrance Pitch".into(), x: 0.25, y: 0.5, page: None });
    side.routes.push(Route { name: "To the sump".into(), colour: "#1e88e5".into(), points: vec![[0.1, 0.1], [0.9, 0.2]], page: None });
    cloud.write_text("Example Pot", "survey.toml", &sidecar::to_toml(&side).unwrap()).unwrap();
    adb.write_app_file(crate::cloud::PHONE_SETTINGS, &serde_json::to_string_pretty(&cfg).unwrap()).unwrap();

    // 2. The app syncs and sees it all, then changes things and syncs again.
    run_instrumented(&serial, "CloudSyncInteropTest", "syncsTheManagersLibrary", "cloudsync");
    run_instrumented(&serial, "CloudSyncInteropTest", "syncsTheAppsChanges", "cloudsync");

    // 3. The manager sees the app's changes in the cloud.
    let names: Vec<String> = cloud.list("Example Pot").unwrap().into_iter().map(|e| e.name).collect();
    assert!(names.contains(&"Trip.md".to_string()), "{names:?}");
    assert!(!names.contains(&"Old notes.md".to_string()), "the app's delete reached the cloud: {names:?}");
    assert_eq!(cloud.read_text("Example Pot", "Trip.md").unwrap().as_deref(), Some(NOTE));
    let mut types = cloud.read_types("Example Pot").unwrap();
    types.sort();
    assert_eq!(types, [("Route guide.pdf".to_string(), "route".to_string()), ("survey.png".to_string(), "survey".to_string())]);
    let side = sidecar::parse(&cloud.read_text("Example Pot", "survey.toml").unwrap().expect("sidecar")).unwrap();
    let routes: Vec<&str> = side.routes.iter().map(|r| r.name.as_str()).collect();
    assert_eq!(routes, ["To the sump", "Drawn on phone"]);

    let _ = cloud.remove("", "Example Pot");
    let _ = reverse(&["--remove", &format!("tcp:{port}")]);
    let _ = std::fs::remove_dir_all(local);
}
