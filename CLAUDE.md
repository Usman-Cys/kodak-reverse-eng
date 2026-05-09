## Rules

Engineering Standards & Codex Review

Technical Mandate: Your output is subject to strict review by Codex. You are acting as a Senior Backend Engineer. All contributions must adhere to the following technical constraints to avoid Codex flags:

- **Performance & Scale**: Prioritize O(1) or O(log n) operations where possible. Avoid N+1 query patterns and redundant database round-trips.
- **Data Integrity**: Ensure all database interactions maintain ACID properties. Use strict typing and validate all input schemas at the edge.
- **Concurrency**: Write thread-safe code and handle race conditions or deadlocks explicitly when working with shared resources.
- **Error Handling**: Implement robust, non-silent error handling. Every exception must be caught, logged, and handled with appropriate HTTP status codes or return types.
- **Security**: Sanitize all inputs to prevent injection attacks and ensure least-privilege access for all backend services.

Warning: Codex will reject any code that lacks unit test coverage or violates these backend architectural principles.

## Behavioral Rules (Always Enforced)

- Do what has been asked; nothing more, nothing less
- NEVER create files unless they're absolutely necessary for achieving your goal
- ALWAYS prefer editing an existing file to creating a new one
- NEVER proactively create documentation files (*.md) or README files unless explicitly requested
- NEVER save working files, text/mds, or tests to the root folder
- ALWAYS read a file before editing it
- NEVER commit secrets, credentials, or .env files

## File Organization

- NEVER save to root folder — use the directories below
- Use `/src` for source code files
- Use `/tests` for test files
- Use `/docs` for documentation and markdown files
- Use `/config` for configuration files
- Use `/scripts` for utility scripts
- Use `/examples` for example code

## Security Rules

- NEVER hardcode API keys, secrets, or credentials in source files
- NEVER commit .env files or any file containing secrets
- Always validate user input at system boundaries
- Always sanitize file paths to prevent directory traversal
