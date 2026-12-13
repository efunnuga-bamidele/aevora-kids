Aevora Kids for Windows __TAG__

## How to install

1. Download `AevoraKids-Windows-__TAG__.zip` below and extract it to your Downloads folder (right-click, Extract All).
2. Open PowerShell as Administrator (Start, type PowerShell, right-click, Run as administrator).
3. Go to the extracted folder and run the one line (use your child's Windows account name and the 8-digit setup code from Aevora Parent):

```powershell
cd "$env:USERPROFILE\Downloads\AevoraKids-Windows-__TAG__"
powershell -ExecutionPolicy Bypass -File .\Install-AevoraKids.ps1 -ChildUser tobi -EnrolCode "1234 5678"
```

The script checks every file against the `SHA256SUMS.txt` inside the zip before it installs anything.
The `SHA256SUMS.txt` attached to this release lists the SHA-256 of the zip and of `install.ps1`.

Full guide: https://github.com/efunnuga-bamidele/aevora-kids/blob/main/docs/WINDOWS_INSTALL.md

This build is not code-signed yet, so Windows may show a warning; see the guide.
