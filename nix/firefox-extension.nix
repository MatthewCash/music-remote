{ lib, buildNpmPackage, nodejs_24, python3 }:

let
  manifest = builtins.fromJSON (builtins.readFile ../extension/manifest.json);
  addonId = manifest.browser_specific_settings.gecko.id;
  xpiPath = "share/mozilla/extensions/${addonId}.xpi";
in
buildNpmPackage (finalAttrs: {
  pname = "music-remote-firefox";
  version = manifest.version;

  # Never include Android builds, vendor checkouts, profiles, tokens, or keys.
  src = lib.fileset.toSource {
    root = ../.;
    fileset = lib.fileset.unions [
      ../extension
      ../package.json
      ../package-lock.json
      ../tsconfig.json
      ../scripts/build-extension.mjs
      ../scripts/package-extension.py
      ../test/adapter.test.js
      ../test/background.test.js
      ../test/popup.test.js
      ../test/pairing.test.js
      ../test/inactivity.test.js
      ../test/extension-package.test.js
      ../test/native-volume.test.js
      ../test/volume-helper.test.py
      ../native
    ];
  };

  nodejs = nodejs_24;
  npmDepsHash = "sha256-sQjHnEfBRELx+kn5mCI2vy7JCQNlRxQc4jao1NZGl+U=";
  nativeBuildInputs = [ python3 ];

  # Uses the same locked dependencies, type-check, compiler, and packager as npm.
  npmBuildScript = "package:extension";
  doCheck = true;
  checkPhase = ''
    runHook preCheck
    node --test test/adapter.test.js test/background.test.js test/popup.test.js \
      test/inactivity.test.js test/extension-package.test.js test/native-volume.test.js test/pairing.test.js
    runHook postCheck
  '';

  installPhase = ''
    runHook preInstall
    install -Dm644 build/extension/firefox.xpi "$out/${xpiPath}"
    runHook postInstall
  '';

  passthru = {
    inherit addonId xpiPath;
    policy = {
      installation_mode = "force_installed";
      install_url = "file://${finalAttrs.finalPackage}/${xpiPath}";
      updates_disabled = true;
    };
  };

  meta = {
    description = "Direct Firefox remote for Morphe YouTube Music";
    license = lib.licenses.gpl3Only;
    platforms = lib.platforms.linux ++ lib.platforms.darwin;
  };
})
