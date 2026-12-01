#!/bin/bash
# SPIKE Q10: the simplest supervisor, a shell loop (as owners' start.sh scripts do). Logs each exit code and start time.
cd "$(dirname "$0")"
export PATH=/usr/lib/jvm/java-21-openjdk-amd64/bin:$PATH
[ -p console ] || mkfifo console
while true; do
  echo "$(date +%s%3N) start" >> loop.log
  ./run.sh nogui < console > server.out 2>&1
  code=$?
  echo "$(date +%s%3N) exit=$code" >> loop.log
  [ -f stop.flag ] && break
  sleep 1
done
