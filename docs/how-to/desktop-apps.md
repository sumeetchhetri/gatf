---
title: Desktop apps (Windows and macOS)
sidebar_position: 39
---

# Desktop apps (Windows and macOS)

GATF drives native desktop apps with the same seleasy commands it uses for web pages, through Appium's desktop drivers: `open appium-windows` (Appium Windows driver) and `open appium-mac2` (Appium Mac2 driver). The app runs on the machine where the Appium server runs.

## Set up the Appium server

On **Windows 10 or 11**:

1. Turn on Developer Mode (Settings → Privacy & security → For developers).
2. Install Node.js, then Appium and the Windows driver: `npm install -g appium`, then `appium driver install windows`.
3. Install WinAppDriver, which the Windows driver uses: `appium driver run windows install-wad`.
4. Start the server: `appium`. GATF connects to `http://127.0.0.1:4723`.

On **macOS**:

1. Install Xcode, then select its Command Line Tools in Xcode → Settings → Locations.
2. Install Node.js, then Appium and the Mac2 driver: `npm install -g appium`, then `appium driver install mac2`. `appium driver doctor mac2` checks the rest.
3. Give Xcode Helper the Accessibility permission (System Settings → Privacy & Security → Accessibility; the app is in `/Applications/Xcode.app/Contents/Developer/Platforms/MacOSX.platform/Developer/Library/Xcode/Agents/`). To skip the automation prompt on each run: `automationmodetool enable-automationmode-without-authentication`.
4. Start the server: `appium`.

A server elsewhere: set `GATF_APPIUM_URL` (or the driver config's `url`). `GATF_CLOUD` does not apply to desktop apps; GATF prints a note and uses the local server.

## Choose the app

The app is a capability on the driver config entry named after the key:

```xml title="gatf-config-desktop.xml"
<gatf-execute-config>
  <testCaseDir>.</testCaseDir>
  <isSeleniumExecutor>true</isSeleniumExecutor>
  <seleniumScripts>
    <string>notepad.sel</string>
  </seleniumScripts>
  <seleniumDriverConfigs>
    <seleniumDriverConfigs>
      <name>appium-windows</name>
      <capabilities>
        <app>C:\Windows\System32\notepad.exe</app>
      </capabilities>
    </seleniumDriverConfigs>
    <seleniumDriverConfigs>
      <name>appium-mac2</name>
      <capabilities>
        <bundleId>com.apple.TextEdit</bundleId>
      </capabilities>
    </seleniumDriverConfigs>
  </seleniumDriverConfigs>
</gatf-execute-config>
```

- Windows: `app` is an `.exe` path, a Store app's AUMID (Windows 11 Notepad is `Microsoft.WindowsNotepad_8wekyb3d8bbwe!App`), or `Root` for the whole desktop. To attach to a window that is already open, set `appTopLevelWindow` to its handle in hex instead. `appArguments` and `appWorkingDir` are passed to the app; `ms:waitForAppLaunch` waits up to that many seconds for it.
- macOS: `bundleId` picks the app (Finder when unset); `appPath` and `arguments` are optional.

Capability names without a prefix get `appium:`, as for the mobile keys.

## Write the script

```sel title="notepad.sel"
open appium-windows
type 'Hello from GATF' id@'15'
?? id@'15' text ='Hello from GATF'
```

```sel title="textedit.sel"
open appium-mac2
? xpath@"//XCUIElementTypeButton[@title='New Document']"
{
	click xpath@"//XCUIElementTypeButton[@title='New Document']"
}
type 'Hello from GATF' class@'XCUIElementTypeTextView'
?? class@'XCUIElementTypeTextView' text ='Hello from GATF'
```

Run them with `gatf test gatf-config-desktop.xml` (both files and the config are in `sample-project/desktop/`; change `seleniumScripts` to `textedit.sel` on a Mac).

Locators on a desktop session:

- `id@` is the accessibility id: the AutomationId on Windows (`15` is classic Notepad's edit box), the identifier on macOS.
- `name@` is the element's Name on Windows; on macOS it also matches the identifier.
- `class@` is the ClassName on Windows (`RichEditD2DPT` is Windows 11 Notepad's text area) and the element type on macOS.
- `tag@` (Windows) and `xpath@` complete the list.

To find these values, inspect the app with Appium Inspector, or with Accessibility Insights on Windows and Accessibility Inspector on macOS.

Web-only commands (`goto`, `back`, frames, tabs, alerts, cookies, `execjs`, CSS/text/semantic locators, `printpdf`) fail the step with a message that names the step and its line. The full list is in [Desktop apps (Appium)](../seleasy/REFERENCE.md#desktop-apps-appium).
