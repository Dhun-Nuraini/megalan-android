# Building on GitHub without uploading a hidden folder

Browsers often skip folders that start with a dot, so the `.github` folder may not upload. Add the file by hand instead:

1. Upload everything else from this folder to your repository (`settings.gradle.kts` and the `app` folder must be there).
2. In the repository choose **Add file > Create new file**.
3. In the name box type exactly `.github/workflows/build.yml`. Typing each `/` makes a folder.
4. Open `build.yml.txt` from this project, copy all of it and paste it into the big box.
5. Press **Commit changes**.
6. Open the **Actions** tab. A run called **Build APK** starts by itself. If not, choose it on the left and press **Run workflow**.
7. When it finishes, open the run and download **megalan-build** at the bottom. It holds the APK, and the test reports if something failed.

If the run is red, open it, click the red step and send me the last 40 lines.
