; Caro-Kann per-user setup wizard. Compiled by `python build.py` (see README).

#ifndef AppVersion
  #define AppVersion "0.1.2"
#endif
#ifndef AppSource
  #define AppSource "..\.build\Caro-Kann"
#endif
#ifndef OutputDir
  #define OutputDir "..\dist"
#endif
#define AppGuid "5E3C9A71-2B4D-4F86-9C1E-7A0D3B6F2C48"

[Setup]
AppId={{{#AppGuid}}
AppName=Caro-Kann
AppVersion={#AppVersion}
AppVerName=Caro-Kann {#AppVersion}
AppPublisher=Caro-Kann
AppCopyright=Copyright (C) 2026 Caro-Kann
VersionInfoVersion={#AppVersion}.0
VersionInfoProductName=Caro-Kann
VersionInfoDescription=Caro-Kann Setup
DefaultDirName={localappdata}\Programs\Caro-Kann
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64os
ArchitecturesInstallIn64BitMode=x64os
MinVersion=10.0
AllowRootDirectory=no
AllowUNCPath=no
LicenseFile={#AppSource}\LICENSE.txt
OutputDir={#OutputDir}
OutputBaseFilename=Caro-Kann-{#AppVersion}-setup-windows-x64
SetupIconFile=..\caro_kann.ico
UninstallDisplayIcon={app}\Caro-Kann.exe
UninstallDisplayName=Caro-Kann {#AppVersion}
WizardStyle=modern
LanguageDetectionMethod=none
UsePreviousLanguage=no
WizardImageFile=wizard.png
WizardSmallImageFile=wizard-small.png
Compression=lzma2/normal
SolidCompression=yes
LZMAUseSeparateProcess=yes
LZMANumBlockThreads=4
; The installed launcher holds this mutex while the IDE runs (launcher/Launcher.cs).
AppMutex=CaroKann.Standalone.Installation.Active
SetupMutex=CaroKann.Setup.Running
DirExistsWarning=no
UsedUserAreasWarning=no

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"
Name: "turkish"; MessagesFile: "compiler:Languages\Turkish.isl"

[CustomMessages]
turkish.NonEmptyDir=Seçilen klasör boş değil ve bir Caro-Kann kurulumu içermiyor:%n%n%1%n%nLütfen boş bir klasör ya da yeni bir klasör adı seçin.
english.NonEmptyDir=The selected folder is not empty and does not contain a Caro-Kann installation:%n%n%1%n%nPlease choose an empty folder or a new folder name.
turkish.UnsafeDir=Yerel bir sürücüde, Windows, proje veya uygulama veri klasörü dışında bir konum seçin. Klasör bağlantıları kurulum konumu olarak kullanılamaz:%n%n%1
english.UnsafeDir=Select a location on a local drive outside Windows, project, or application data folders. Folder links cannot be used as installation locations:%n%n%1
turkish.ExistingInstall=Caro-Kann zaten şu konumda kurulu:%n%n%1%n%nKurulumu onarmak için bu konumu seçin. Konumu değiştirmek için önce mevcut kurulumu kaldırın.
english.ExistingInstall=Caro-Kann is already installed here:%n%n%1%n%nSelect this location to repair the installation. To change the location, uninstall it first.
turkish.UnownedInstall=Windows'a kayıtlı Caro-Kann kurulumunun işaretçisi eksik. Önce Windows Ayarları'ndan eski kurulumu kaldırın:%n%n%1
english.UnownedInstall=The registered Caro-Kann installation is missing its ownership marker. Remove the old installation in Windows Settings first:%n%n%1
turkish.InvalidRegistration=Windows'taki Caro-Kann kurulum kaydında geçerli bir klasör yolu bulunamadı. Devam etmek için önce Windows Ayarları'ndaki Uygulamalar listesinden eski kurulumu kaldırın.
english.InvalidRegistration=The Windows registration for Caro-Kann does not contain a valid installation folder. Remove the old installation from Apps in Windows Settings before continuing.
turkish.LinkedUninstall=Kurulum klasöründe veya bu klasörün yolunda bir dosya ya da klasör bağlantısı var. Kaldırmadan önce bağlantıyı kurulum yolundan çıkarın:%n%n%1
english.LinkedUninstall=The installation folder or its path contains a file or folder link. Remove the link from the installation path before uninstalling:%n%n%1

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Flags: unchecked

[Files]
Source: "{#AppSource}\*"; DestDir: "{app}"; Excludes: "\jbr\jmods,\jbr\include"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "Caro-Kann.installed"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\Caro-Kann"; Filename: "{app}\Caro-Kann.exe"; WorkingDir: "{app}"; Comment: "Caro-Kann IDE"
Name: "{autodesktop}\Caro-Kann"; Filename: "{app}\Caro-Kann.exe"; WorkingDir: "{app}"; Comment: "Caro-Kann IDE"; Tasks: desktopicon

[Run]
Filename: "{app}\Caro-Kann.exe"; Description: "{cm:LaunchProgram,Caro-Kann}"; Flags: nowait postinstall skipifsilent

[Code]
const
  UninstallKey = 'Software\Microsoft\Windows\CurrentVersion\Uninstall\{{#AppGuid}}_is1';
  FileAttributeReparsePoint = $400;
  DriveRemovable = 2;
  DriveFixed = 3;

function WindowsFileAttributes(Path: String): Integer;
  external 'GetFileAttributesW@kernel32.dll stdcall';

function WindowsDriveType(Root: String): Cardinal;
  external 'GetDriveTypeW@kernel32.dll stdcall';

function IsDirEmpty(Dir: String): Boolean;
var
  FindRec: TFindRec;
begin
  Result := False;
  if FindFirst(AddBackslash(Dir) + '*', FindRec) then
  try
    Result := True;
    repeat
      if (FindRec.Name <> '.') and (FindRec.Name <> '..') then
      begin
        Result := False;
        Break;
      end;
    until not FindNext(FindRec);
  finally
    FindClose(FindRec);
  end;
end;

function AtOrBelow(Path, Root: String): Boolean;
begin
  Result := Pos(Lowercase(AddBackslash(Root)), Lowercase(AddBackslash(Path))) = 1;
end;

function IsProtectedPath(Dir, ReservedPath: String): Boolean;
var
  ShortPath: String;
begin
  ReservedPath := RemoveBackslashUnlessRoot(ExpandFileName(ReservedPath));
  ShortPath := GetShortName(ReservedPath);
  Result := AtOrBelow(Dir, ReservedPath) or AtOrBelow(ReservedPath, Dir) or
    ((ShortPath <> '') and AtOrBelow(Dir, ShortPath));
end;

function HasLinkedAncestor(Dir: String): Boolean;
var
  Attributes: Integer;
begin
  Result := False;
  while Length(Dir) > 3 do
  begin
    Attributes := WindowsFileAttributes(Dir);
    if (Attributes <> -1) and ((Attributes and FileAttributeReparsePoint) <> 0) then
    begin
      Result := True;
      Exit;
    end;
    Dir := ExtractFileDir(Dir);
  end;
end;

function HasLinkedPayload(Dir: String): Boolean;
var
  FindRec: TFindRec;
begin
  Result := False;
  if FindFirst(AddBackslash(Dir) + '*', FindRec) then
  try
    repeat
      if (FindRec.Name <> '.') and (FindRec.Name <> '..') then
      begin
        Result := (FindRec.Attributes and FileAttributeReparsePoint) <> 0;
        if not Result and ((FindRec.Attributes and FILE_ATTRIBUTE_DIRECTORY) <> 0) then
          Result := HasLinkedPayload(AddBackslash(Dir) + FindRec.Name);
        if Result then
          Break;
      end;
    until not FindNext(FindRec);
  finally
    FindClose(FindRec);
  end;
end;

function DestinationError(Dir: String): String;
var
  RegisteredDir, ProfileDir: String;
  DriveType: Cardinal;
begin
  Result := FmtMessage(CustomMessage('UnsafeDir'), [Dir]);
  Dir := RemoveBackslashUnlessRoot(ExpandFileName(Dir));
  if Length(Dir) <= 3 then
    Exit;
  if (Dir[2] <> ':') or (Dir[3] <> '\') then
    Exit;
  DriveType := WindowsDriveType(Copy(Dir, 1, 3));
  if (DriveType <> DriveFixed) and (DriveType <> DriveRemovable) then
    Exit;
  ProfileDir := GetEnv('USERPROFILE');
  if ((ProfileDir <> '') and IsProtectedPath(Dir, AddBackslash(ProfileDir) + 'Caro-KannProjects')) or
    IsProtectedPath(Dir, ExpandConstant('{win}')) or
    IsProtectedPath(Dir, ExpandConstant('{userappdata}\Caro-Kann')) or
    IsProtectedPath(Dir, ExpandConstant('{localappdata}\Caro-Kann')) or HasLinkedAncestor(Dir) then
    Exit;

  if RegKeyExists(HKCU, UninstallKey) then
  begin
    Result := CustomMessage('InvalidRegistration');
    if not RegQueryStringValue(HKCU, UninstallKey, 'InstallLocation', RegisteredDir) or
      (Trim(RegisteredDir) = '') then
      if not RegQueryStringValue(HKCU, UninstallKey, 'Inno Setup: App Path', RegisteredDir) then
        Exit;
    if Length(RegisteredDir) <= 3 then
      Exit;
    if (RegisteredDir[2] <> ':') or (RegisteredDir[3] <> '\') then
      Exit;
    RegisteredDir := RemoveBackslashUnlessRoot(ExpandFileName(RegisteredDir));
    if CompareText(Dir, RegisteredDir) <> 0 then
      Result := FmtMessage(CustomMessage('ExistingInstall'), [RegisteredDir])
    else if not FileExists(AddBackslash(Dir) + 'Caro-Kann.installed') then
      Result := FmtMessage(CustomMessage('UnownedInstall'), [Dir])
    else if HasLinkedPayload(Dir) then
      Result := FmtMessage(CustomMessage('UnsafeDir'), [Dir])
    else
      Result := '';
    Exit;
  end;

  if FileExists(Dir) or (DirExists(Dir) and not IsDirEmpty(Dir)) then
    Result := FmtMessage(CustomMessage('NonEmptyDir'), [Dir])
  else
    Result := '';
end;

function NextButtonClick(CurPageID: Integer): Boolean;
var
  Error: String;
begin
  Result := True;
  if (CurPageID = wpSelectDir) and not WizardSilent then
  begin
    Error := DestinationError(WizardDirValue);
    if Error <> '' then
    begin
      MsgBox(Error, mbError, MB_OK);
      Result := False;
    end;
  end;
end;

{ Final guard for every mode, including silent installs with /DIR=. }
function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  Result := DestinationError(ExpandConstant('{app}'));
end;

function InitializeUninstall: Boolean;
var
  Dir, Error: String;
begin
  Dir := RemoveBackslashUnlessRoot(ExpandConstant('{app}'));
  Result := not HasLinkedAncestor(Dir) and not HasLinkedPayload(Dir);
  if not Result then
  begin
    Error := FmtMessage(CustomMessage('LinkedUninstall'), [Dir]);
    Log(Error);
    if not UninstallSilent then
      MsgBox(Error, mbError, MB_OK);
  end;
end;
