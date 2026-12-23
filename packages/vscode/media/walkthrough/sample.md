# What a line diff shows

```diff
-  private int timeout = 30;
+  private int timeout = 45;
   ...
-  driver.findElement(By.id("login")).click();
-  new WebDriverWait(driver, Duration.ofSeconds(10)).until(ready);
+  driver.findElement(By.cssSelector(".login-button")).click();
+  new WebDriverWait(driver, Duration.ofSeconds(20)).until(ready);
```

# What DiffSense tells you

```
LoginTest.timeout
  private int timeout = 30 → private int timeout = 45
  Impact: MEDIUM

LoginTest.login() › locator
  By.id("login") → By.cssSelector(".login-button")
  Impact: MEDIUM

LoginTest.login() › wait strategy
  Duration.ofSeconds(10) → Duration.ofSeconds(20)
  Impact: MEDIUM

Unchanged: LoginTest.login() › assertion
```

The timeout grew, the locator moved to a CSS class, the explicit wait doubled, and the assertion is untouched. That is the review question answered without reading every line.
