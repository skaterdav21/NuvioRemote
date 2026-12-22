#define Build GetEnv("BUILD")
[Setup]
AppId={{6E3B2B0C-5F0E-4C1E-9C55-2C8B7A3E7272}
AppName=Nuvio Remote
AppVersion=1.0.{#Build}
AppPublisher=skaterdav21
DefaultDirName={localappdata}\Programs\Nuvio Remote
DisableProgramGroupPage=yes
DisableDirPage=yes
; Per user, so updates never ask for an administrator.
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.17763
OutputDir=out
OutputBaseFilename=NuvioRemote-Setup
SetupIconFile=NuvioRemote\app.ico
UninstallDisplayIcon={app}\NuvioRemote.exe
WizardStyle=modern
Compression=lzma2
SolidCompression=yes
CloseApplications=force
[Files]
Source: "publish\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs
[Icons]
Name: "{userprograms}\Nuvio Remote"; Filename: "{app}\NuvioRemote.exe"
Name: "{userdesktop}\Nuvio Remote"; Filename: "{app}\NuvioRemote.exe"; Tasks: desktop
[Tasks]
Name: desktop; Description: "Desktop shortcut"
[Registry]
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueName: "NuvioRemote"; Flags: uninsdeletevalue dontcreatekey
[Run]
Filename: "{app}\NuvioRemote.exe"; Description: "Open Nuvio Remote"; Flags: nowait postinstall skipifsilent
Filename: "{app}\NuvioRemote.exe"; Parameters: "{code:TrayFlag}"; Flags: nowait; Check: WizardSilent
[Code]
function TrayFlag(Param: String): String;
begin
  if ExpandConstant('{param:TRAY|0}') = '1' then Result := '--tray' else Result := '';
end;
// An update: the app that started this is on its way out. Wait for it instead of failing on "still running".
function InitializeSetup(): Boolean;
var i: Integer;
begin
  for i := 1 to 60 do begin
    if not CheckForMutexes('NuvioRemoteScreen') then break;
    if not WizardSilent then break;
    Sleep(500);
  end;
  Result := True;
end;
