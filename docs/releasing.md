# Releasing to Maven Central

## Once

1. Sign in at [central.sonatype.com](https://central.sonatype.com) with GitHub. Under *Namespaces* there
   should be a verified `io.github.…` entry. It has to equal `group` in
   [`build.gradle.kts`](../build.gradle.kts), letter for letter; if it doesn't, change `group`.
2. Create a signing key. The address becomes public, so use GitHub's no-reply one. gpg asks for a
   passphrase, which is needed at every release:

   ```powershell
   & "C:\Program Files\Git\usr\bin\gpg.exe" --quick-gen-key "Aryan Mori <270829180+Kiyotaka6433@users.noreply.github.com>" rsa4096 sign 3y
   ```

3. Publish its public half, with the 40-character fingerprint that the last command printed:

   ```powershell
   & "C:\Program Files\Git\usr\bin\gpg.exe" --keyserver keyserver.ubuntu.com --send-keys FINGERPRINT
   ```

## Every release

1. Set `version` in `build.gradle.kts`, add the release to `CHANGELOG.md`, commit, and wait for CI.
2. Build the signed bundle:

   ```powershell
   ./gradlew -Prelease "-Psigning.gnupg.executable=C:/Program Files/Git/usr/bin/gpg.exe" :starter:centralBundle
   ```

   If gpg says that `keyboxd` is "probably not installed", it can't find Git's libraries. Run this in the same window
   and try again:

   ```powershell
   $env:Path += ";C:\Program Files\Git\usr\bin"
   ```

   With more than one key on the computer, add `-Psigning.gnupg.keyName=FINGERPRINT`, or gpg may pick the wrong one.

3. Upload `starter/build/fetchwise-VERSION-central.zip` under *Publish Component*, wait for the
   validation, and press *Publish*. **A published version can never be changed or removed.**
4. Tag the commit `vVERSION` and push the tag.
5. Once the version shows up on Maven Central, set the new version in the README.
