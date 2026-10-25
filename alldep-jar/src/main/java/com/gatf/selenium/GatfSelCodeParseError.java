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

import com.gatf.selenium.SeleniumTest.GatfRunTimeError;

/** Δ207 — promoted from Command's nested GatfSelCodeParseError (the last nested classes, left by Δ182). */
public class GatfSelCodeParseError extends GatfRunTimeError {
    	Object[] details;
    	List<GatfSelCodeParseError> multiple = new ArrayList<GatfSelCodeParseError>();
        public GatfSelCodeParseError(String message, Object[] o) {
            super(message);
            details = new Object[] {o[0], o[1], o[5], "", column(o), null};
        }
        public GatfSelCodeParseError(String message, Object[] o, Throwable e) {
            super(message, e);
            details = new Object[] {o[0], o[1], o[5], e.getMessage(), column(o), null};
        }
        /** Wave-4 merge: a parse error with its reason and no JDK cause. */
        public GatfSelCodeParseError(String message, Object[] o, String reason) {
            super(message);
            details = new Object[] {o[0], o[1], o[5], reason, column(o), null};
        }
        /**
         * Wave-4 merge (Δ203's ask): every parse error has a column. Unless a caller knows better ({@link #at}), it is the
         * 1-based column where the statement starts, i.e. its first non-blank character.
         */
        static Integer column(Object[] o) {
            if(o == null || o.length == 0 || !(o[0] instanceof String)) return null;
            String l = (String) o[0];
            for(int i = 0; i < l.length(); i++) if(!Character.isWhitespace(l.charAt(i))) return i + 1;
            return 1;
        }
        public GatfSelCodeParseError(List<GatfSelCodeParseError> errs) {
            super("");
            multiple = errs;
        }
        public Object[] getDetails() {
        	return details;
        }
        public List<GatfSelCodeParseError> getAllErrors() {
        	return multiple;
        }
        /** Δ163p: details[4] = 1-based column (or null), details[5] = compiler text for the editor's "details" toggle (or null). */
        public GatfSelCodeParseError at(Integer column, String more) {
            if(details != null && details.length >= 4) details = new Object[] {details[0], details[1], details[2], details[3], column, more};
            return this;
        }
}
