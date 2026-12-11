{
  description = "Local GitHub Actions (linux.yml) environment for building and testing NeoForge";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
  };

  outputs = { self, nixpkgs }:
    let
      systems = [ "x86_64-linux" "aarch64-linux" ];
      forAllSystems = f: nixpkgs.lib.genAttrs systems (system: f system);

      mkSystem = system:
        let
          pkgs = import nixpkgs { inherit system; };
          jdk = pkgs.temurin-bin-17;
          mvn = pkgs.maven.override { jdk_headless = jdk; };
          arch = if system == "aarch64-linux" then "arm64" else "x64";

          fhs = pkgs.buildFHSEnv {
            name = "neoforge-ci";

            targetPkgs = pkgs: with pkgs; [
              # Toolchain (matches actions/setup-java temurin 17 + Maven + scripts)
              jdk
              mvn
              git
              cacert
              perl
              python3
              bash
              coreutils
              gnused
              gnugrep
              gnutar
              gzip
              findutils
              procps
              which

              # Xvfb & desktop/mime tools (matches linux.yml apt-get + add-to-menu.sh)
              xvfb-run
              shared-mime-info
              desktop-file-utils
              xdg-utils

              # GTK3, JavaFX, and libGDX/LWJGL runtime libraries
              gtk3
              gsettings-desktop-schemas
              glib
              cairo
              pango
              gdk-pixbuf
              atk
              at-spi2-atk
              at-spi2-core
              dbus
              freetype
              fontconfig
              dejavu_fonts
              liberation_ttf
              mesa
              libglvnd
              alsa-lib
              zlib
              stdenv.cc.cc.lib

              # X11 libraries
              libx11
              libxext
              libxtst
              libxi
              libxrender
              libxrandr
              libxcursor
              libxxf86vm
              libxinerama
              libxfixes
              libxdamage
              libxcomposite
              libxcb
            ];

            profile = ''
              export JAVA_HOME="${jdk}"
              export ARCH="''${ARCH:-${arch}}"
              if [ -f "$PWD/.github/workflows/linux.yml" ]; then
                export WORK="''${WORK:-$PWD/_linux}"
                export OUT="''${OUT:-$PWD/_linux/out}"
                if [ -z "''${FORGE_REF:-}" ]; then
                  export FORGE_REF="$(sed -n 's/^[[:space:]]*FORGE_REF:[[:space:]]*//p' "$PWD/.github/workflows/linux.yml" | head -n 1)"
                fi
              fi
              export SSL_CERT_FILE="${pkgs.cacert}/etc/ssl/certs/ca-bundle.crt"
              export XDG_DATA_DIRS="${pkgs.gtk3}/share/gsettings-schemas/${pkgs.gtk3.name}:${pkgs.gsettings-desktop-schemas}/share/gsettings-schemas/${pkgs.gsettings-desktop-schemas.name}:''${XDG_DATA_DIRS:-/usr/local/share:/usr/share}"
            '';

            runScript = "bash -l";
          };

          mkApp = name: cmd:
            let
              bin = pkgs.writeShellScriptBin name ''
                set -euo pipefail
                if [ ! -f "$PWD/linux/empaquetar.sh" ] || [ ! -f "$PWD/linux/probar.sh" ]; then
                  echo "Error: run this from the root of the neoforge-plus repository." >&2
                  exit 1
                fi
                exec ${fhs}/bin/neoforge-ci -c ${pkgs.lib.escapeShellArg cmd}
              '';
            in
            {
              type = "app";
              program = "${bin}/bin/${name}";
            };

          ci = mkApp "neoforge-ci" ''
            set -euo pipefail
            echo "Running NeoForge Linux CI (ARCH=$ARCH, FORGE_REF=$FORGE_REF)"
            bash linux/empaquetar.sh
            bash linux/probar.sh
          '';
        in
        {
          packages.fhs = fhs;
          devShells.default = fhs.env;
          apps = {
            default = ci;
            inherit ci;
            build = mkApp "neoforge-build" ''
              set -euo pipefail
              echo "Running NeoForge Linux build (ARCH=$ARCH, FORGE_REF=$FORGE_REF)"
              bash linux/empaquetar.sh
            '';
            test = mkApp "neoforge-test" ''
              set -euo pipefail
              echo "Running NeoForge Linux tests (ARCH=$ARCH, WORK=$WORK, OUT=$OUT)"
              bash linux/probar.sh
            '';
          };
        };

      perSystem = forAllSystems mkSystem;
    in
    {
      packages = forAllSystems (system: perSystem.${system}.packages);
      devShells = forAllSystems (system: perSystem.${system}.devShells);
      apps = forAllSystems (system: perSystem.${system}.apps);
    };
}
