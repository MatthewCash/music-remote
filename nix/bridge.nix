{ lib, runCommand, writeShellApplication, python3, wireplumber }:
let
  python = python3.withPackages (ps: [ ps.websockets ]);
  source = lib.fileset.toSource {
    root = ../.;
    fileset = lib.fileset.unions [ ../native/bridge.py ../native/volume.py ../native/volume-client.conf ../test/bridge-helper.test.py ];
  };
  helper = writeShellApplication {
    name = "music-remote-bridge";
    runtimeInputs = [ python wireplumber ];
    text = ''
      exec python3 -B ${source}/native/bridge.py
    '';
  };
in runCommand "music-remote-bridge" {
  meta = {
    description = "Firefox-owned authenticated phone bridge and PipeWire volume control";
    license = lib.licenses.gpl3Only;
    platforms = lib.platforms.linux;
    mainProgram = "music-remote-bridge";
  };
} ''
  ${lib.getExe python} -B ${source}/test/bridge-helper.test.py
  mkdir -p "$out/bin" "$out/lib/mozilla/native-messaging-hosts"
  ln -s ${lib.getExe helper} "$out/bin/music-remote-bridge"
  cat > "$out/lib/mozilla/native-messaging-hosts/music_remote_bridge.json" <<EOF
  ${builtins.toJSON {
    name = "music_remote_bridge";
    description = "Music Remote PC bridge";
    path = lib.getExe helper;
    type = "stdio";
    allowed_extensions = [ "music-remote@music-remote.local" ];
  }}
  EOF
''
