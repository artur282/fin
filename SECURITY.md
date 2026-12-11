# Security policy

## Supported versions

| Version | Supported |
|---------|-----------|
| 0.1.x   | yes       |
| < 0.1   | no        |

## Reporting a vulnerability

Do not open a public issue for a security problem.

Use GitHub private vulnerability reporting:

https://github.com/artur282/fin/security/advisories/new

Include, when possible:

- affected version or commit;
- operating system and runtime version;
- a minimal reproduction;
- the impact and the attack path;
- a suggested fix, if you have one.

Never include real API keys, access tokens, private rental listings, personal finance data or personal documents. Redact them before sending.

## Scope

In scope:

- the source code in this repository;
- the shared platform core shipped here;
- the CLI and MCP surfaces;
- the documented configuration and secret-handling paths.

Out of scope:

- vulnerabilities in third-party AI providers;
- local machine compromise outside this application;
- social engineering;
- reports without a reproducible impact.

## Response

This is a personal project maintained by one person. I aim to acknowledge a report within 7 days and to publish a fix or a mitigation as soon as it is verified. I will credit the reporter unless they ask to stay anonymous.

## Safe harbor

Good-faith security research is welcome. Do not access, modify or exfiltrate other people's data, and do not run destructive tests against public infrastructure. If in doubt, ask first through the private advisory.
