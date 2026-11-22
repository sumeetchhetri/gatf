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
package com.gatf.executor.core;

/**
 * Δ240c: a run filter ({@code --grep}, {@code --tag}, {@code --focus}, or the tests named by a {@code --last-failed}
 * report) matched no test in the suite. {@code gatf test}, {@code -executor} and {@code -selenium} exit 2 on it ("nothing
 * ran"), not 1. A RuntimeException, so every other caller (the console's Execute view, schedules) sees the same error.
 */
public class NoTestMatchedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public NoTestMatchedException(String message) {
        super(message);
    }
}
