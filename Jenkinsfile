// Tests the Android app and Caving Manager on Linux and Windows.
//
// Agents are picked by label, so nothing here depends on one machine:
//   linux    JDK 17-25, the Android SDK (ANDROID_HOME, platform 36), Rust, a C++ compiler and
//            Qt 6.8+ with QML and QtPdf (qmake6 or qmake on PATH, or QMAKE set)
//   windows  the same, with Rust's MSVC toolchain, Visual Studio's C++ build tools and Qt for
//            MSVC (QT_DIR, QMAKE, qmake on PATH, or C:\Qt\6.*\msvc*_64)
// Untick a platform when starting a build to skip it, e.g. when no Windows agent exists.
// Only the unit tests run; the ignored tests need a phone or an S3 server (see
// docs/building-and-testing.md).

pipeline {
    agent none

    parameters {
        booleanParam(name: 'LINUX', defaultValue: true, description: 'Test on a Linux agent')
        booleanParam(name: 'WINDOWS', defaultValue: true, description: 'Test on a Windows agent')
    }

    options {
        buildDiscarder(logRotator(numToKeepStr: '30'))
        timeout(time: 90, unit: 'MINUTES')
        disableConcurrentBuilds()
    }

    stages {
        stage('Test') {
            matrix {
                axes {
                    axis {
                        name 'PLATFORM'
                        values 'linux', 'windows'
                    }
                }
                when {
                    beforeAgent true
                    expression { params[env.PLATFORM.toUpperCase()] }
                }
                agent { label "${PLATFORM}" }
                stages {
                    stage('Android unit tests') {
                        steps {
                            script {
                                if (isUnix()) {
                                    sh './gradlew --no-daemon testDebugUnitTest'
                                } else {
                                    bat 'gradlew.bat --no-daemon testDebugUnitTest'
                                }
                            }
                        }
                        post {
                            always {
                                junit testResults: 'app/build/test-results/testDebugUnitTest/*.xml',
                                      allowEmptyResults: true
                            }
                        }
                    }
                    stage('Manager unit tests') {
                        steps {
                            dir('management_app') {
                                script {
                                    if (isUnix()) {
                                        sh 'cargo test --locked'
                                    } else {
                                        powershell '''
                                            $ErrorActionPreference = "Stop"
                                            . .\\qt-env.ps1
                                            cargo test --locked
                                            if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
                                        '''
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
