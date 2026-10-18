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

/** Δ182 — promoted verbatim from the nested Command.SettingCommand (window + browser family; inherits the same members/nested types). */
public class SettingCommand extends Command {
        String type;
        String value;
        SettingCommand(String val, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] parts = val.trim().split("[\t ]+");
            if(parts.length>1) {
                parts[0] = parts[0].trim();
                type = parts[0];
                value = state.unsanitize(parts[1].trim());
                if(type.equalsIgnoreCase("width") || type.equalsIgnoreCase("height") || type.equalsIgnoreCase("posx") || type.equalsIgnoreCase("posy")) {
                	try {
                		Integer.parseInt(value);
					} catch (Exception e) {
						throwParseError(cmdDetails, new RuntimeException("Value needs to be an integer for (width|height|posx|posy) settings"));
					}
                }
            } else {
                //excep
            }
        }
        String value() {
            return value;
        }
        String toCmd() {
            return "setting " + type + " " + value;
        }
        String javacode() {
            String cvn = state.varname();
            if(type.equalsIgnoreCase("width")) {
                return "Dimension "+cvn+" = ___cw___.manage().window().getSize();\n___cw___.manage().window().setSize(new Dimension("+value+", "+cvn+".getHeight()));";
            } else if(type.equalsIgnoreCase("height")) {
                return "Dimension "+cvn+" = ___cw___.manage().window().getSize();\n___cw___.manage().window().setSize(new Dimension("+cvn+".getWidth(), "+value+"));";
            } else if(type.equalsIgnoreCase("posx")) {
                return "Point "+cvn+" = ___cw___.manage().window().getPosition();\n___cw___.manage().window().setPosition(new Point("+value+", "+cvn+".getY()));";
            } else if(type.equalsIgnoreCase("posy")) {
                return "Point "+cvn+" = ___cw___.manage().window().getPosition();\n___cw___.manage().window().setPosition(new Point("+cvn+".getX(), "+value+"));";
            } else if(type.equalsIgnoreCase("clk_focus")) {
                return "addSettingVal(___cw___, \""+esc(type)+"\", \""+esc(value)+"\");";
            }
            return "";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Add Settings",
        		"\tsetting {width|height|posx|posy|clk_focus} {value} {value}?",
        		"Examples :-",
        		"\tsetting width 100",
        		"\tsetting height 100",
        		"\tsetting posx 100",
        		"\tsetting posy 100",
        		"\tsetting clk_focus true",
            };
        }
    /** Δ207: parse factory for `setting` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new SettingCommand(cmd.substring(8).trim(), cmdDetails, state);
    }
}
