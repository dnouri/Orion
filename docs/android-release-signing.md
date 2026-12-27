# Sign an Orion Android release

Pull requests and normal pushes produce `stellar-orion-native-unsigned-apk`. Do not distribute that artifact. To publish an APK, dispatch the build workflow on `main` and have a release reviewer approve `sign-release-apk`. The signing job does not check out the repository or run Gradle. It downloads the unsigned APK by artifact ID from the same run, signs it, and attests the signed file before it uploads `stellar-orion-native-apk`.

## Retire the old signing credentials

1. Remove any `STELLAR_*` signing credentials from repository secrets and from organization secrets that grant this repository access. Use only environment secrets for the new credentials.
2. In **Actions > Caches**, delete all entries whose key begins with `stellar-orion-release-jks-`. To list them, run:

   ```sh
   gh cache list --repo dnouri/Orion --key stellar-orion-release-jks-
   ```

3. Review the certificates on any APKs already distributed. Treat a private key that used the old cache or hardcoded password as potentially exposed. Plan its replacement before signing another APK.

Changing the old cache key does not delete the old cache or restrict which jobs can read the key. It also leaves signing material in a job that runs code from pull requests. The new workflow never caches a release key.

Android normally rejects an update signed with an unrelated key. If existing installations use a different key, plan a migration and a backup before you distribute the first APK with the new key. Do not tell users to uninstall automatically.

## Protect the `release` environment

Set up the protection rules before you add the secrets or dispatch the workflow.

1. Protect `main`. Require review before merging changes, including changes to the build workflow. Do not allow direct pushes or bypasses.
2. In **Settings > Environments**, create or edit an environment named `release`.
3. Under **Deployment protection rules**, enable **Required reviewers** and add trusted release reviewers. Enable **Prevent self-review** so a different person must approve the release. Disable administrator bypass of the protection rules.
4. Under **Deployment branches and tags**, choose **Selected branches and tags**. Allow only the branch `main`. Do not add a tag rule.
5. Before you add secrets, confirm the reviewer and bypass settings in GitHub. List the deployment rules and confirm that the only entry is `main` with type `branch`:

   ```sh
   gh api repos/dnouri/Orion/environments/release/deployment-branch-policies \
     --jq '[.branch_policies[] | {name,type}]'
   ```

The job condition checks that the workflow was dispatched on `main`. The environment rules also enforce the branch restriction outside the workflow, where a pull request cannot change it.

## Create and record the fork's key

Create a key outside CI on a trusted machine. Do not use the upstream key or the old fallback key. Run these commands outside the repository. `keytool` prompts for the keystore password.

```sh
umask 077
keytool -genkeypair -storetype PKCS12 -keystore stellar-orion-release.p12 \
  -alias stellar_release_key -keyalg RSA -keysize 3072 -validity 10000 \
  -dname 'CN=Stellar Orion Android Release'
keytool -list -v -keystore stellar-orion-release.p12 -alias stellar_release_key
```

Record the certificate's SHA-256 fingerprint in a trusted location independent of the APK download. Give the fingerprint to the people and tools that verify releases. Back up the keystore and its password securely. Do not commit the keystore or place it in an artifact or cache.

## Add the environment secrets

After the workflow is on `main` and the environment protections are in place, add these values under **Environment secrets** for `release`:

- `STELLAR_KEYSTORE_BASE64`: The base64-encoded contents of `stellar-orion-release.p12`. Base64 does not encrypt the file.
- `STELLAR_KEYSTORE_PASSWORD`: The keystore password.
- `STELLAR_KEY_PASSWORD`: The password for the private key. Use the same password for both secrets if you created the PKCS12 file with the commands above.
- `STELLAR_KEY_ALIAS`: The alias you gave to `keytool`, such as `stellar_release_key`.

To set the encoded file without printing it or saving a second copy, run:

```sh
base64 < stellar-orion-release.p12 | tr -d '\n' |
  gh secret set STELLAR_KEYSTORE_BASE64 --repo dnouri/Orion --env release
```

The job fails if any of the four values is missing. It removes the temporary keystore after signing and does not upload it.

## Dispatch and verify the release

Install Android SDK Build Tools and put `apksigner` on your `PATH` before you verify a release.

1. Run `gh workflow run build.yml --repo dnouri/Orion --ref main`.
2. Open the run and record its numeric run ID and full commit SHA. As a release reviewer, confirm that the commit is the one approved for release before you approve the `release` job. Do not approve a different commit because `main` has moved.
3. Set `run_id` and `approved_commit` to the values you recorded. Check that the run succeeded, used `workflow_dispatch`, and matches the approved SHA. Download the signed artifact into an empty directory:

   ```sh
   run_id='<numeric run ID>'
   approved_commit='<full approved commit SHA>'
   gh run view "$run_id" --repo dnouri/Orion --json event,headSha,headBranch,conclusion
   gh run download "$run_id" --repo dnouri/Orion --name stellar-orion-native-apk
   ```

4. Verify the attestation against the approved commit and the certificate against the fingerprint you recorded independently. Do not distribute the APK unless both checks pass.

   ```sh
   gh attestation verify stellar-orion-4x-native.apk --repo dnouri/Orion \
     --signer-workflow dnouri/Orion/.github/workflows/build.yml \
     --source-ref refs/heads/main --source-digest "$approved_commit"
   apksigner verify --print-certs stellar-orion-4x-native.apk
   ```
