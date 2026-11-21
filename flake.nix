{
  description = "Music Remote Firefox extension";

  inputs.nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";

  outputs = { self, nixpkgs }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" "aarch64-darwin" ];
      forAllSystems = nixpkgs.lib.genAttrs systems;
    in {
      packages = forAllSystems (system:
        let
          pkgs = nixpkgs.legacyPackages.${system};
          extension = pkgs.callPackage ./nix/firefox-extension.nix { };
        in {
          firefox-extension = extension;
          default = extension;
        } // nixpkgs.lib.optionalAttrs pkgs.stdenv.hostPlatform.isLinux {
          volume-helper = pkgs.callPackage ./nix/volume-helper.nix { };
          bridge = pkgs.callPackage ./nix/bridge.nix { };
        });

      checks = forAllSystems (system: {
        firefox-extension = self.packages.${system}.firefox-extension;
      } // nixpkgs.lib.optionalAttrs (nixpkgs.lib.hasSuffix "-linux" system) {
        volume-helper = self.packages.${system}.volume-helper;
        bridge = self.packages.${system}.bridge;
      });
    };
}
