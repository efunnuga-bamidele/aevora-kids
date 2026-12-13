# Third-party notices

Novrin Kids is licensed under the Apache License 2.0 (see `LICENSE` and `NOTICE`).
It uses the third-party components below. Only direct dependencies are listed.
Test-only components are marked; they are not shipped in the apps.

## Bundled library with a copyleft licence

| Component | Version | Licence | Source |
| --- | --- | --- | --- |
| spake2-android (`com.github.MuntashirAkon.spake2-java:spake2-android`), by Muntashir Al-Islam | 3.0.0 | LGPL-3.0 | https://github.com/MuntashirAkon/spake2-java |

spake2-android is used unmodified and linked as a separate library. Its source is
at the URL above.

## Android app (`apps/android`)

| Component | Version | Licence | Source |
| --- | --- | --- | --- |
| androidx.core:core-ktx | 1.19.1 | Apache-2.0 | https://developer.android.com/jetpack/androidx |
| androidx.activity:activity-compose | 1.13.0 | Apache-2.0 | https://developer.android.com/jetpack/androidx |
| androidx.swiperefreshlayout:swiperefreshlayout | 1.1.0 | Apache-2.0 | https://developer.android.com/jetpack/androidx |
| androidx.work:work-runtime-ktx | 2.12.0 | Apache-2.0 | https://developer.android.com/jetpack/androidx |
| androidx.compose:compose-bom (selects material3 and ui) | 2026.12.00 | Apache-2.0 | https://developer.android.com/jetpack/androidx |
| androidx.compose.material3:material3 | set by the BOM | Apache-2.0 | https://developer.android.com/jetpack/androidx |
| androidx.compose.ui:ui | set by the BOM | Apache-2.0 | https://developer.android.com/jetpack/androidx |
| org.jetbrains.kotlinx:kotlinx-serialization-json | 1.13.0 | Apache-2.0 | https://github.com/Kotlin/kotlinx.serialization |
| org.junit:junit-bom, junit-jupiter, junit-platform-launcher (test only) | 6.1.3 | EPL-2.0 | https://github.com/junit-team/junit5 |

## Windows service (`apps/windows`)

| Component | Version | Licence | Source |
| --- | --- | --- | --- |
| Microsoft.Extensions.Hosting | 10.0.16 | MIT | https://github.com/dotnet/runtime |
| Microsoft.Extensions.Hosting.WindowsServices | 10.0.16 | MIT | https://github.com/dotnet/runtime |
| Microsoft.NET.Test.Sdk (test only) | 18.13.0 | MIT | https://github.com/microsoft/vstest |
| xunit (test only) | 2.9.3 | Apache-2.0 | https://github.com/xunit/xunit |
| xunit.runner.visualstudio (test only) | 3.1.5 | Apache-2.0 | https://github.com/xunit/visualstudio.xunit |

## Parent web app (`apps/parent`)

Licences are those the npm registry reports for the exact version in `package.json`.

| Component | Version | Licence | Source |
| --- | --- | --- | --- |
| @supabase/ssr | ^0.12.7 | MIT | https://github.com/supabase/ssr |
| @supabase/supabase-js | ^2.120.0 | MIT | https://github.com/supabase/supabase-js |
| next | 16.5.1 | MIT | https://github.com/vercel/next.js |
| qrcode | ^1.5.4 | MIT | https://github.com/soldair/node-qrcode |
| react | 19.3.1 | MIT | https://github.com/facebook/react |
| react-dom | 19.3.1 | MIT | https://github.com/facebook/react |
| server-only | ^0.0.1 | MIT | https://github.com/vercel/next.js |

## Verification

Licences for the Windows and parent-app packages were read from the NuGet nuspec and
npm registry metadata. The `spake2-java` licence is read from its repository (LGPL-3.0).
The Android licences (AndroidX, Compose, WorkManager, kotlinx.serialization, JUnit)
are the projects' published licences, taken from their repositories and not from the
resolved artifact metadata.
