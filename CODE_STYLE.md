# Java style for postgresql-embedded

Apply these conventions when adding or editing Java under `src/main/java` and
`src/test/java` in this library. Keep formatting changes local to the code
being edited.

- Use `UpperCamelCase` for types, `lowerCamelCase` for methods and variables,
  and `UPPER_SNAKE_CASE` for constants.
- Indent blocks with four spaces. Align wrapped arguments or chained calls
  consistently within each statement.
- Place opening braces on the declaration or control statement line. Keep
  `else`, `catch`, and `finally` on the same line as the preceding closing brace.
- Place the opening parenthesis immediately after the name in method and
  constructor declarations and calls. Use a space before the opening
  parenthesis after control keywords such as `if`, `for`, `while`, and `catch`.
- Group non-static imports from the library and its dependencies first,
  followed by `java.*` imports, then static imports. Separate groups with a
  blank line.
- Separate method and constructor declarations with a blank line.

```java
private static Path prepareDirectory(String directory) {
    try {
        if (directory != null) {
            return Files.createDirectories(Path.of(directory));
        }
        return Files.createTempDirectory("postgresql-");
    } catch (IOException e) {
        throw new IllegalStateException("Failed to prepare PostgreSQL directory", e);
    }
}
```
