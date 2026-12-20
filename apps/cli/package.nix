{
  lib,
  rustPlatform,
  pkg-config,
  aws-lc,
}:

let
  version = (lib.importTOML ./Cargo.toml).package.version;
in
rustPlatform.buildRustPackage {
  pname = "nestodo-cli";
  inherit version;

  src = lib.fileset.toSource {
    root = ./.;
    fileset = lib.fileset.unions [
      ./Cargo.toml
      ./Cargo.lock
      ./src
    ];
  };
  cargoLock.lockFile = ./Cargo.lock;

  # nixpkgs builds aws-lc-sys against the system AWS-LC (AWS_LC_SYS_USE_SYSTEM=1),
  # which aws-lc-sys finds through pkg-config.
  nativeBuildInputs = [ pkg-config ];
  buildInputs = [ aws-lc ];

  doCheck = false;

  doInstallCheck = true;
  installCheckPhase = ''
    runHook preInstallCheck
    $out/bin/nestodo --version | grep -Fx 'nestodo ${version}'
    runHook postInstallCheck
  '';

  meta = {
    description = "Manage your todos from the terminal";
    homepage = "https://github.com/yagipass/nestodo";
    license = with lib.licenses; [
      mit
      asl20
    ];
    mainProgram = "nestodo";
  };
}
