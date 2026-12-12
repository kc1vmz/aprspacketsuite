@echo off
rd /s/q target
mkdir target
echo Gathering files for upload to Github

copy ..\README.md target
copy ..\installers\linux\aprs_packet_suite_installer.sh target
copy ..\installers\linux\aprs_packet_suite_uninstaller.sh target
copy ..\installers\windows\aprs_packet_suite_installer.bat target
copy ..\target\aprs-packet-suite-1.0.0.jar target
copy ..\target\aprs-packet-suite-1.0.0.deb target