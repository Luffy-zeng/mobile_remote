param([switch]$WindowsOnly,[switch]$AndroidOnly)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
Set-Location $root
# Keep build tools and environment separate from the user's installed Rust toolchains.
$prev=@{}
function Set-TransportEnvironment([string]$name,[string]$value){
    if(!$prev.ContainsKey($name)){$prev[$name]=[Environment]::GetEnvironmentVariable($name,'Process')}
    [Environment]::SetEnvironmentVariable($name,$value,'Process')
}
try{
    if(Test-Path "$root/.tools/rust/cargo/bin/cargo.exe"){
        Set-TransportEnvironment CARGO_HOME "$root/.tools/rust/cargo"
        Set-TransportEnvironment RUSTUP_HOME "$root/.tools/rust/toolchains"
        Set-TransportEnvironment PATH "$env:CARGO_HOME/bin;$env:PATH"
    }
    # Keep build machine paths out of panic messages embedded in release binaries.
    # Encoded flags keep paths with spaces intact, including the Android linker flag.
    $flags=@("--remap-path-prefix=$root=/src","--remap-path-prefix=$env:USERPROFILE=/home/build")
    if($env:CARGO_HOME){$flags+="--remap-path-prefix=$env:CARGO_HOME=/cargo"}
    Set-TransportEnvironment CARGO_ENCODED_RUSTFLAGS ($flags -join [char]31)
    if(!$AndroidOnly){
        Set-TransportEnvironment CARGO_TARGET_DIR "$root/.work/cargo"
        cargo build --locked --release --manifest-path internet/Cargo.toml -j 8
        if($LASTEXITCODE){throw 'Windows transport build failed'}
    }
    if(!$WindowsOnly){
        $ndk="$env:NDK_ROOT/toolchains/llvm/prebuilt/windows-x86_64/bin"
        if(!(Test-Path "$ndk/llvm-ar.exe")){throw 'Point NDK_ROOT to your Android NDK r27 or later'}
        Set-TransportEnvironment PATH "$ndk;$env:PATH"
        foreach($target in 'aarch64-linux-android','x86_64-linux-android','armv7-linux-androideabi'){
            $key=$target.Replace('-','_')
            $compiler=$target.Replace('armv7-','armv7a-')
            $clang="$ndk/$compiler"+"26-clang.cmd"
            Set-TransportEnvironment CARGO_TARGET_DIR "$root/.work/cargo-$target"
            Set-TransportEnvironment ("CARGO_TARGET_"+$key.ToUpper()+"_LINKER") $clang
            Set-TransportEnvironment ("CC_"+$key) $clang
            Set-TransportEnvironment ("AR_"+$key) "$ndk/llvm-ar.exe"
            Set-TransportEnvironment CARGO_ENCODED_RUSTFLAGS (($flags+@('-C','link-arg=-Wl,-z,max-page-size=16384')) -join [char]31)
            cargo build --locked --release --manifest-path internet/Cargo.toml --target $target -j 8
            if($LASTEXITCODE){throw "Android transport build failed for $target"}
        }
    }
    cargo metadata --format-version 1 --locked --manifest-path internet/Cargo.toml > .work/cargodata.json
    if($LASTEXITCODE){throw 'Unable to resolve transport notices'}
    node internet/notices.mjs .work/cargodata.json
    if($LASTEXITCODE){throw 'Unable to write transport notices'}
} finally {
    foreach($entry in $prev.GetEnumerator()){
        [Environment]::SetEnvironmentVariable($entry.Key,$entry.Value,'Process')
    }
}
