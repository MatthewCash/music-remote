{ lib, runCommand, writeShellApplication, python3, wireplumber }:

let
  helper = writeShellApplication {
    name = "music-remote-volume";
    runtimeInputs = [ python3 wireplumber ];
    text = ''
      exec python3 ${tests}/native/volume.py
    '';
  };
  tests = lib.fileset.toSource {
    root = ../.;
    fileset = lib.fileset.unions [ ../native/volume.py ../native/volume-client.conf ../test/volume-helper.test.py ];
  };
in
runCommand "music-remote-volume" {
  nativeBuildInputs = [ python3 ];
  meta = {
    description = "Minimal Firefox native host for PipeWire output volume";
    license = lib.licenses.gpl3Only;
    platforms = lib.platforms.linux;
    mainProgram = "music-remote-volume";
  };
} ''
  python3 -B ${tests}/test/volume-helper.test.py
  mkdir -p "$out/bin" "$out/lib/mozilla/native-messaging-hosts"
  ln -s ${lib.getExe helper} "$out/bin/music-remote-volume"
  cat > "$out/lib/mozilla/native-messaging-hosts/music_remote_volume.json" <<EOF
  ${builtins.toJSON {
    name = "music_remote_volume";
    description = "Music Remote system volume";
    path = lib.getExe helper;
    type = "stdio";
    allowed_extensions = [ "music-remote@music-remote.local" ];
  }}
  EOF
''
