#define DiaryName "Дневник"
#define ReleaseDir "{app}\releases\" + DiaryVersion

[Setup]
AppId={{B82E7FDD-095F-4154-A153-148194B08B35}
AppName={#DiaryName}
AppVersion={#DiaryVersion}
VersionInfoVersion={#DiaryVersion}
AppUpdatesURL=https://github.com/GodPens656/To-do-list/releases/latest
DefaultDirName={localappdata}\Programs\Diary
DefaultGroupName={#DiaryName}
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
SetupIconFile=..\..\..\assets\dnevnik.ico
UninstallDisplayIcon={#ReleaseDir}\Diary.exe
DisableProgramGroupPage=yes
DisableWelcomePage=no
WizardStyle=modern dynamic
WizardBackColorDynamicDark=#172130
WizardImageBackColorDynamicDark=#172130
WizardSmallImageBackColorDynamicDark=#172130
CloseApplications=yes
RestartApplications=no
Compression=lzma2
SolidCompression=yes
OutputDir={#OutputPath}
OutputBaseFilename=Diary-Compose-{#DiaryVersion}-x64-Setup

[Languages]
Name: "russian"; MessagesFile: "compiler:Languages\Russian.isl"

[CustomMessages]
LaunchDiary=Открыть Дневник
UpgradeWelcome=Обновление Дневника
UpgradeDescription=Установленная версия: %1.%nНовая версия: %2.%n%nЗаписи, настройки и вложения сохранятся.
DowngradeMessage=Уже установлена более новая версия Дневника (%1).
InstallPathTooLong=Путь установки слишком длинный. Выберите папку с более коротким путём.

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; Flags: unchecked

[Files]
Source: "{#AppImage}\*"; DestDir: "{#ReleaseDir}"; Flags: recursesubdirs createallsubdirs ignoreversion

[Icons]
Name: "{group}\{#DiaryName}"; Filename: "{#ReleaseDir}\Diary.exe"; WorkingDir: "{#ReleaseDir}"
Name: "{userdesktop}\{#DiaryName}"; Filename: "{#ReleaseDir}\Diary.exe"; WorkingDir: "{#ReleaseDir}"; Tasks: desktopicon

[InstallDelete]
Type: files; Name: "{userdesktop}\{#DiaryName}.lnk"; Tasks: not desktopicon; Check: HadDesktopIcon

[Run]
Filename: "{#ReleaseDir}\Diary.exe"; WorkingDir: "{#ReleaseDir}"; Description: "{cm:LaunchDiary}"; Flags: nowait postinstall skipifsilent

[Code]
var
  PreviousRelease: String;

function InitializeSetup: Boolean;
var
  PreviousVersion, IncomingVersion: Int64;
  Index: Integer;
begin
  Result := True;
  PreviousRelease := GetPreviousData('DiaryRelease', '');
  for Index := 1 to Length(PreviousRelease) do
    if Pos(PreviousRelease[Index], '0123456789.') = 0 then
    begin
      PreviousRelease := '';
      Exit;
    end;
  if not StrToVersion(PreviousRelease, PreviousVersion) then
  begin
    PreviousRelease := '';
    Exit;
  end;
  if StrToVersion('{#DiaryVersion}', IncomingVersion) and
    (ComparePackedVersion(PreviousVersion, IncomingVersion) > 0) then
  begin
    if not WizardSilent then
      SuppressibleMsgBox(FmtMessage(CustomMessage('DowngradeMessage'), [PreviousRelease]), mbError, MB_OK, IDOK);
    Result := False;
  end;
end;

procedure InitializeWizard;
begin
  if (PreviousRelease <> '') and (PreviousRelease <> '{#DiaryVersion}') then
  begin
    WizardForm.WelcomeLabel1.Caption := CustomMessage('UpgradeWelcome');
    WizardForm.WelcomeLabel2.Caption := FmtMessage(CustomMessage('UpgradeDescription'), [PreviousRelease, '{#DiaryVersion}']);
  end;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  Result := '';
  if Length(ExpandConstant('{#ReleaseDir}')) + 1 + {#DiaryImagePathLength} >= 260 then
    Result := CustomMessage('InstallPathTooLong');
end;

procedure RegisterExtraCloseApplicationsResources;
var
  PreviousLauncher: String;
begin
  if PreviousRelease <> '' then
  begin
    PreviousLauncher := ExpandConstant('{app}\releases\') + PreviousRelease + '\Diary.exe';
    if FileExists(PreviousLauncher) then
      RegisterExtraCloseApplicationsResource(False, PreviousLauncher);
  end;
end;

procedure RegisterPreviousData(PreviousDataKey: Integer);
begin
  SetPreviousData(PreviousDataKey, 'DiaryRelease', '{#DiaryVersion}');
  SetPreviousData(PreviousDataKey, 'DiaryDesktopIcon', IntToStr(Ord(WizardIsTaskSelected('desktopicon'))));
end;

function HadDesktopIcon: Boolean;
begin
  Result := GetPreviousData('DiaryDesktopIcon', '0') = '1';
end;

procedure CurStepChanged(CurStep: TSetupStep);
var
  PreviousImage: String;
begin
  if (CurStep = ssDone) and (PreviousRelease <> '') and (PreviousRelease <> '{#DiaryVersion}') then
  begin
    PreviousImage := ExpandConstant('{app}\releases\') + PreviousRelease;
    if FileExists(PreviousImage + '\Diary.exe') then
      if not DelTree(PreviousImage, True, True, True) then
        Log('Could not remove the previous application image: ' + PreviousImage);
  end;
end;


