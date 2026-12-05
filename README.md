# Family X OC Managers

Spring Boot service behind the DSS OC Prioritiser. It stores each faction's OC settings (blocked crimes, min CPR, paid/unpaid, priority rules), signs members in with their Torn key, and keeps the crime list in step with Torn's API.

Live at `https://familyxocmanagers-production.up.railway.app`.

- Java 21, Spring Boot 3.3, Postgres, Flyway (tables are created on first start)
- Railway builds it from the `Dockerfile`
- Design: see the "DSS OC Faction Control – Service Design" doc

---

## Railway setup (one time)

You need: the Railway project with the app service (`familyxocmanagers`) and the database service called **Postgres**, Git, and PowerShell.

### 1. Put the code on GitHub

From the unzipped folder (e.g. `C:\Users\danie\Desktop\oc-manager`):

```powershell
cd C:\Users\danie\Desktop\oc-manager
git init
git add .
git commit -m "OC managers service v1.0.0"
git branch -M main
git remote add origin https://github.com/<you>/familyx-oc-managers.git
git push -u origin main
```

Create the empty repo on GitHub first (private is fine). Don't commit any keys: `.gitignore` already skips `.env`.

### 2. Point the Railway service at the repo

1. Railway → your project → the `familyxocmanagers` service → **Settings** → **Source** → **Connect Repo** → pick the repo, branch `main`.
2. Still in Settings, under **Build**, it should say it found a **Dockerfile**. Nothing else to set.
3. Under **Networking**, keep the existing public domain `familyxocmanagers-production.up.railway.app`. If it asks for a port, use **8080** (the app also reads Railway's `PORT`).

### 3. Make three secrets in PowerShell

Run this locally. It prints values to paste into Railway. **Save the admin key in your password manager**: you need it for every admin call, and only its hash goes to Railway.

```powershell
function New-Secret([int]$bytes) {
  $b = New-Object byte[] $bytes
  [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b)
  [Convert]::ToBase64String($b)
}
$adminKey = (New-Secret 30) -replace '[^A-Za-z0-9]', ''
$sha = [Security.Cryptography.SHA256]::Create()
$adminHash = -join ($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($adminKey)) | ForEach-Object { $_.ToString('x2') })

"ADMIN KEY (keep this, don't put it in Railway): $adminKey"
"ADMIN_KEY_HASH=$adminHash"
"JWT_SECRET=$(New-Secret 48)"
"SECRET_ENC_KEY=$(New-Secret 32)"
```

`SECRET_ENC_KEY` encrypts the stored Torn key. If you ever change it, set the service key again (step 6).

### 4. Add the variables to the app service

Railway → `familyxocmanagers` → **Variables** → **Raw Editor**, paste, then fill in the three values from step 3:

```
PGHOST=${{Postgres.PGHOST}}
PGPORT=${{Postgres.PGPORT}}
PGDATABASE=${{Postgres.PGDATABASE}}
PGUSER=${{Postgres.PGUSER}}
PGPASSWORD=${{Postgres.PGPASSWORD}}
ADMIN_KEY_HASH=<from step 3>
JWT_SECRET=<from step 3>
SECRET_ENC_KEY=<from step 3>
```

The `${{Postgres.…}}` lines are Railway references to your database service called Postgres, so the password never has to be copied by hand. Click **Update Variables**; Railway redeploys.

### 5. Check the deploy

1. **Deployments** → latest → **View logs**. You should see Flyway migrating to version 1, then `Started OcManagerApplication`, then
   `Catalogue refresh (startup) skipped: No Torn catalogue key set` — that's expected until step 6.
2. Open `https://familyxocmanagers-production.up.railway.app/api/health` in a browser → `{"status":"ok"}`.

If the deploy fails with a database connection error, check the variable names in step 4 match exactly and that the database service really is named `Postgres`.

---

## First-time admin calls (PowerShell)

Set these once per PowerShell window:

```powershell
$base  = "https://familyxocmanagers-production.up.railway.app/api"
$admin = @{ "X-Admin-Key" = "<your admin key from step 3>" }
```

### 6. Set the Torn key for the crime list

Any Public-level key works. It's stored encrypted and never shown again. The call also fetches the crime list straight away, so a good answer proves the key works.

```powershell
Invoke-RestMethod -Method Put -Uri "$base/admin/service-key" -Headers $admin -ContentType "application/json" `
  -Body (@{ apiKey = "<16-character Torn key>" } | ConvertTo-Json)
```

Expected: `crimes: 35` (or however many Torn lists now).

### 7. Import the sheet

Creates Capacity X (9357), Phoenix X (29107), Med X (9528), Helvete X (18560, copy of Capacity X) and Circle X (22932) with their settings and rules.

```powershell
Invoke-RestMethod -Method Post -Uri "$base/admin/import" -Headers $admin | ConvertTo-Json -Depth 5
```

Running it again skips factions that already have settings. `$base/admin/import?force=true` overwrites them.

### 8. Add the first editor(s) for each faction

Repeat per person and faction. Editors can then add or remove other editors themselves in the settings screen.

```powershell
Invoke-RestMethod -Method Post -Uri "$base/admin/factions/9357/editors" -Headers $admin -ContentType "application/json" `
  -Body (@{ playerId = 1561637; playerName = "Dsuttz" } | ConvertTo-Json)
```

### 9. Check everything

```powershell
Invoke-RestMethod -Uri "$base/admin/factions" -Headers $admin | Format-Table
```

Each faction should show 33 configured crimes and at least one editor.

---

## Other admin calls

| What | Call |
| --- | --- |
| Add a new faction | `Invoke-RestMethod -Method Post -Uri "$base/admin/factions" -Headers $admin -ContentType "application/json" -Body (@{ factionId = 12345; name = "New X" } \| ConvertTo-Json)` |
| Turn a faction off/on | `Invoke-RestMethod -Method Patch -Uri "$base/admin/factions/12345" -Headers $admin -ContentType "application/json" -Body (@{ active = $false } \| ConvertTo-Json)` |
| Remove an editor | `Invoke-RestMethod -Method Delete -Uri "$base/admin/factions/9357/editors/1561637" -Headers $admin` |
| Refresh crime list now | `Invoke-RestMethod -Method Post -Uri "$base/admin/catalogue/refresh" -Headers $admin` |

The crime list also refreshes daily at 04:17 UTC and on start-up if it's over a day old.

---

## Member API (used by the DSS module)

| Method | Path | Who |
| --- | --- | --- |
| POST | `/api/auth/session` `{apiKey}` | Anyone → `{enabled:false}` or token + `isEditor` |
| GET | `/api/catalogue` | Member |
| GET | `/api/config` | Member (`ETag`, `If-None-Match` → 304) |
| PUT | `/api/config/crimes/{crimeKey}` | Editor (`If-Match` → 409 if stale) |
| PUT | `/api/config/rules` | Editor |
| POST | `/api/config/copy-from/{factionId}` | Editor |
| GET | `/api/factions` | Editor (other factions to copy from) |
| GET/POST | `/api/editors` | Editor (POST `{playerId}`; name looked up from Torn) |
| DELETE | `/api/editors/{playerId}` | Editor |
| GET | `/api/audit?before=&limit=` | Editor |

Rule types: `PAUSED_FIRST`, `PAUSING_WITHIN` (`params.hours` 1–168), `RECRUITING`, `HIGHEST_DIFFICULTY_MET`, `EVERYTHING_ELSE`.

## Running locally

```powershell
$env:PGHOST="localhost"; $env:PGDATABASE="ocmanager"; $env:PGUSER="postgres"; $env:PGPASSWORD="..."
$env:ADMIN_KEY_HASH="..."; $env:JWT_SECRET="..."; $env:SECRET_ENC_KEY="..."
mvn spring-boot:run
```
