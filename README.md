Generic Automated Test Framework (GATF)
=========

**GATF** is a automated test generator and acceptance testing framework(laid on top of asyn-http-client and Soap-ws). Provides multiple components namely the **Test Generator**, the **Test Executor** , the **Config Tool** and the **Selenium Executor**

GATF Acceptance Test executor is data-type agnostic, which means that your testcases can be in any formats like XML, JSON or plain old CSV. Whereas the Test generator generates only XML files (so that even complex data structures can be suuported within your testcases) 

> The primary goal of GATF is Automation with Simplicity.

> Documentation needs a serious update, thats next on my agenda

Other important features
==========
1. Comparative Env Testing
2. Concurrent User Testing
3. Performance Testing
4. Load Testing
5. UI Testing
6. Reporting Engine
7. Remote Agent for Distributed Testing
8. Workflow Testing
9. Data Source Integrations
	- SQL
	- MongoDB
	- Files (XML/JSON/CSV/XLS/XLSX/ODT)
	
Maven Usage
========
Add the jitpack gatf repo in your pom
```
<repositories>
	<repository>
	    <id>jitpack.io</id>
	    <url>https://jitpack.io</url>
	</repository>
</repositories>
```
Add Dependency in your pom
```
<dependency>
    <groupId>com.github.sumeetchhetri.gatf</groupId>
    <artifactId>gatf-alldep-jar</artifactId>
    <version>1.0.1</version>
</dependency>
```

License
------
Apache License Version 2.0

**Free Software, Hell Yeah!**
<br/>
**Happy Gatfying**
