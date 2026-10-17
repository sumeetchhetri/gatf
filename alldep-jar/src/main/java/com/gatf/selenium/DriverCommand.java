/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
package com.gatf.selenium;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;

/** Δ182 — promoted verbatim from the nested Command.DriverCommand (window + browser family; inherits the same members/nested types). */
public class DriverCommand extends Command {
        SeleniumDriverConfig config;
        DriverCommand(SeleniumDriverConfig config, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            this.config = config;
        }
        String name() {
            return name;
        }
        String toCmd() {
            return "";
        }
		public static String[] toSampleSelCmd() {
			return null;
		}
        String javacode() {
            StringBuilder b = new StringBuilder();
            String rUrl = config.getUrl();
            if(StringUtils.isBlank(rUrl)) {
            	rUrl = "http://127.0.0.1:4723/wd/hub";
            }
            
            b.append("boolean logconsole = false, logdebug = false, lognw = false;\n");
            List<String> rprops = new ArrayList<>();
            for (Map.Entry<String, String> e : config.getCapabilities().entrySet())
            {
            	if(e.getKey().equalsIgnoreCase("logconsole") && e.getValue().toLowerCase().trim().matches("1|on|true")) {
            		b.append("\nlogconsole = true;\n");
            		rprops.add("logconsole");
            	} else if(e.getKey().equalsIgnoreCase("logdebug") && e.getValue().toLowerCase().trim().matches("1|on|true")) {
            		b.append("\nlogdebug = true;\n");
            		rprops.add("logdebug");
                } else if(e.getKey().equalsIgnoreCase("lognw") && e.getValue().toLowerCase().trim().matches("1|on|true")) {
            		b.append("\nlognw = true;\n");
            		rprops.add("lognw");
                }
            }
            for (String rp : rprops) {
            	config.getCapabilities().remove(rp);
			}
            // strip serialization noise ("class"/"property") that legacy XML configs baked into
            // these maps via <class>linked-hash-map</class>/<property>..</property> elements; they
            // are not valid Selenium capabilities/prefs and make newer Selenium reject newSession
            config.getCapabilities().remove("class");
            config.getCapabilities().remove("property");
            if(config.getProperties()!=null) {
                config.getProperties().remove("class");
                config.getProperties().remove("property");
            }
            if(state.hasRouteCommand || state.hasEmulateCommand) b.append("__route_bidi__();\n");   // M4/M8: before the driver is created
            b.append("/*GATF_ST_DRIVER_INIT_"+(config.getName().toUpperCase())+"*/");
            DriverInitCodegen.append(b, config, rUrl, fileLineDetails);   // G8: per-browser driver-options codegen
            b.append("initBrowser(get___d___(), logconsole, logdebug, lognw, "+state.hasNetapixCommand+");\n");
            
            boolean isDocker = "true".equalsIgnoreCase(System.getProperty("D_DOCKER")!=null?System.getProperty("D_DOCKER"):System.getenv("D_DOCKER"));
            if(isDocker) {
            	String tmp = System.getProperty("SCREEN_WIDTH")!=null?System.getProperty("SCREEN_WIDTH"):System.getenv("SCREEN_WIDTH");
            	String tmp1 = System.getProperty("SCREEN_HEIGHT")!=null?System.getProperty("SCREEN_HEIGHT"):System.getenv("SCREEN_HEIGHT");
            	if(StringUtils.isNotBlank(tmp) && StringUtils.isNotBlank(tmp1)) {
            		try {
						SettingCommand ws = new SettingCommand("width "+Integer.valueOf(tmp.trim()), new Object[] {}, state);
						SettingCommand wh = new SettingCommand("height "+Integer.valueOf(tmp1.trim()), new Object[] {}, state);
						b.append("WebDriver ___cw___ = get___d___();");
						b.append(ws.javacode());
						b.append(wh.javacode());
					} catch (Exception e) {
					}
            	}
            }
            return b.toString();
        }
        int weight() {
            return 2;
        }
}
