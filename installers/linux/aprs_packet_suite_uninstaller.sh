#!/bin/bash
HOST_OS=$(uname)
if [ "$HOST_OS" = "Linux" ]; then
  echo "Welcome to the APRS Packet Suite UNinstaller for Linux"

  # default environment variables
  APP_CONFIRM_UNINSTALL=Y

  read -e -i $APP_CONFIRM_UNINSTALL -p "Do you want to uninstall APRS Packet Suite (Y/n)?: " APP_CONFIRM_UNINSTALL

  if [[ "$APP_CONFIRM_UNINSTALL" =~ ^[Yy]$ ]]; then
    # fall through
    echo Starting uninstall of APRS Packet Suite
  else
    #any other answer - exit
    exit 1
  fi

  echo Backing up /etc/environment
  sudo cp /etc/environment /etc/environment.pre_aprsps_uninstall

  echo Removing environment variables from /etc/environment
  sudo sed -i '/APRSPS_INSTALL_DIR/d' /etc/environment

  echo Removing services
  sudo systemctl stop aprs-packet-suite
  sudo systemctl disable aprs-packet-suite
  sudo rm /etc/systemd/system/aprs-packet-suite.service
  sudo systemctl daemon-reload

  if [ -n "${APRSPS_INSTALL_DIR+x}" ]; then
    echo Deleting APRS Packet Suite application
    sudo rm aprs-packet-suite*.jar
    echo Not deleting ${APRSPS_INSTALL_DIR} - delete independently.
  else
    echo APRS Packet Suite installation directory unknown - delete independently.
  fi

  if [ -n "${APRSPS_LOG_DIR+x}" ]; then
    echo Not deleting ${APRSPS_LOG_DIR} - delete independently.
  else
    echo APRS Packet Suite log directory unknown - delete independently.
  fi

  if [ -n "${APRSPS_DATA_DIR+x}" ]; then
    echo Not deleting ${APRSPS_DATA_DIR} - delete independently.
  else
    echo APRS Packet Suite data directory unknown - delete independently.
  fi

  APP_CONFIRM_UNINSTALL=

elif [ "$HOST_OS" = "Darwin" ]; then
  echo "This is a Mac Machine - not yet supported"
  exit 1
else
  echo "Unsupported OS -" $HOST_OS
  exit 1
fi

echo "APRS Packet Suite uninstallation complete."
