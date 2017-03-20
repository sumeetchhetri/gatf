package com.gatf.selenium;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

import org.openqa.selenium.By;
import org.openqa.selenium.SearchContext;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.interactions.Actions;
import org.openqa.selenium.logging.LoggingPreferences;
import org.openqa.selenium.remote.CapabilityType;
import org.openqa.selenium.remote.DesiredCapabilities;
import org.openqa.selenium.support.ui.WebDriverWait;

import com.gatf.executor.core.AcceptanceTestContext;
import com.google.common.base.Function;

import junit.framework.Assert;

public class Test extends SeleniumTest implements Serializable {
    public Test(AcceptanceTestContext ___cxt___, int index) {
        super("test1.sel", ___cxt___, index);
    }

    public void close() {
        if (get___d___() != null) get___d___().close();
      }

    public void quit() {
        if (get___d___() != null) get___d___().quit();
      }

      public SeleniumTest copy(AcceptanceTestContext ctx, int index) {
        return new Test(ctx, index);
      }

      public void setupDriverchrome(LoggingPreferences ___lp___) throws Exception {
          DesiredCapabilities ___dc___ = DesiredCapabilities.chrome();
          ___dc___.setCapability(CapabilityType.LOGGING_PREFS, ___lp___);
          set___d___(new org.openqa.selenium.chrome.ChromeDriver(___dc___));
          setBrowserName("chrome");
        }

        public void setupDriverappiumios(LoggingPreferences ___lp___) throws Exception {
          DesiredCapabilities ___dc___ =
              new DesiredCapabilities("ios", "null", org.openqa.selenium.Platform.MAC);
          ___dc___.setCapability(CapabilityType.LOGGING_PREFS, ___lp___);
          set___d___(
              new io.appium.java_client.ios.IOSDriver(
                  new java.net.URL("http://127.0.0.1:4723/wd/hub"), ___dc___));
          setBrowserName("appium-ios");
        }

        @SuppressWarnings("unchecked")
        public Map<String, SeleniumResult> execute(LoggingPreferences ___lp___) throws Exception {
          addTest("chrome");
          addTest("appium-ios");
          startTest();
          quit();
          setupDriverchrome(___lp___);
          _execute(___lp___);
          quit();
          setupDriverappiumios(___lp___);
          _execute(___lp___);
          return get__result__();
        }

        public int concurrentExecutionNum() {
          return 0;
        }

        @SuppressWarnings("unchecked")
        public void _execute(LoggingPreferences ___lp___) throws Exception {
          try {
            SearchContext ___sc___1 = get___d___();
            WebDriver ___cw___ = get___d___();
            WebDriver ___ocw___ = ___cw___;
            List<WebElement> ___ce___ = null;

            try {
              Thread.sleep(100);
            } catch (Exception ___e___1) {
            }
            List<String> ___w___1 = new java.util.ArrayList<String>(___ocw___.getWindowHandles());
            if (___w___1 != null && 1 >= 0 && ___w___1.size() > 1) {
              ___cw___ = ___ocw___.switchTo().window(___w___1.get(1));
            }
            ___sc___1 = ___cw___;
            ___cw___.close();
            ___ocw___.switchTo().window(___ocw___.getWindowHandles().iterator().next());
            ___cw___ = ___ocw___;
            ___sc___1 = ___cw___;

            try {
              Thread.sleep(1000);
            } catch (Exception ___e___2) {
            }
            pushResult(new SeleniumTestResult(get___d___(), this, ___lp___));
          } catch (Throwable ___e___3) {
            pushResult(new SeleniumTestResult(get___d___(), this, ___e___3, ___lp___));
          }
        }
      }

