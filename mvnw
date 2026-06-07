#!/bin/sh
# Minimal Maven wrapper — downloads Maven 3.9.6 on first use
set -e
MVN_VERSION="3.9.6"
MVN_DIR="$HOME/.m2/wrapper/apache-maven-$MVN_VERSION"
MVN_URL="https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$MVN_VERSION/apache-maven-$MVN_VERSION-bin.tar.gz"

if [ ! -f "$MVN_DIR/bin/mvn" ]; then
  echo "Downloading Apache Maven $MVN_VERSION ..."
  mkdir -p "$MVN_DIR"
  curl -fsSL "$MVN_URL" | tar xz -C "$MVN_DIR" --strip-components=1 \
    || { rm -rf "$MVN_DIR"; echo "Download failed. Install Maven manually."; exit 1; }
fi

exec "$MVN_DIR/bin/mvn" "$@"
