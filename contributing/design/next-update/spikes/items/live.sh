#!/bin/bash
# live.sh <node> <port>: server, then a client each time client.go appears, until stop appears. One slot.
node=$1; port=$2; W=/home/user/wt/bugs; D=/tmp/claude-0/s/158261292841/scratchpad/bugs/live/$node; mkdir -p $D; cd $W
R=$W/run/$node/server; mkdir -p $R; echo eula=true > $R/eula.txt
[ -f $R/server.properties ] || cat > $R/server.properties <<P
server-ip=127.0.0.1
server-port=$port
online-mode=false
level-type=minecraft\:flat
spawn-protection=0
view-distance=4
simulation-distance=4
gamemode=creative
difficulty=peaceful
P
(./gradlew :$node:runServer > $D/server.log 2>&1; echo "GRADLE_EXIT=$?" >> $D/server.log) & sp=$!
C=$W/run/$node/client; mkdir -p $C
while [ ! -f $D/stop ] && kill -0 $sp 2>/dev/null; do
  if [ -f $D/client.go ]; then rm $D/client.go
    cat > $C/options.txt <<O
onboardAccessibility:false
joinedFirstServer:true
skipMultiplayerWarning:true
tutorialStep:none
renderDistance:3
simulationDistance:5
pauseOnLostFocus:false
maxFps:15
graphicsMode:0
guiScale:3
showSubtitles:true
soundCategory_music:0.0
narrator:0
O
    python3 -I - $C/servers.dat 127.0.0.1:$port <<'PY'
import struct,sys
s=lambda x: struct.pack(">H",len(x))+x.encode()
b=b"\x0a"+s("")+b"\x09"+s("servers")+b"\x0a"+struct.pack(">i",1)
b+=b"\x08"+s("name")+s("t")+b"\x08"+s("ip")+s(sys.argv[2])+b"\x01"+s("acceptTextures")+b"\x01"+b"\x01"+s("hidden")+b"\x00"+b"\x00"+b"\x00"
open(sys.argv[1],"wb").write(b)
PY
    (ALSOFT_DRIVERS=null LIBGL_ALWAYS_SOFTWARE=1 xvfb-run -a -s "-screen 0 854x480x24" -f $D/xauth bash -c 'echo $DISPLAY > '$D'/display; ./gradlew :'$node':runClient -Pmcport='$port > $D/client.log 2>&1; echo "GRADLE_EXIT=$?" >> $D/client.log) &
  fi
  sleep 1
done
rm -f $D/stop
# Only processes of this worktree's own run directories.
for p in $(pgrep -f "/home/user/wt/bugs/run/$node/(server|client)"); do kill $p 2>/dev/null; done
sleep 8; for p in $(pgrep -f "/home/user/wt/bugs/run/$node/(server|client)"); do kill -9 $p 2>/dev/null; done
