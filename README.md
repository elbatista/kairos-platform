# Kairos MCP Server — Pre-Prototype

This repository contains an early pre-prototype of the future **KAIROS** platform: **Knowledge Architecture for Incremental Reasoning Over Data Sources**.

The current implementation is intentionally simple. It exposes a Neo4j graph database to an LLM through an MCP server. The LLM can discover the graph structure, infer Cypher queries from that structure, execute safe read-only queries, and answer questions using live graph data.

This is not yet the full KAIROS architecture. It is a first experimental bridge between an LLM/agent and a Neo4j knowledge graph.

## Purpose

Modern LLMs are powerful reasoning engines, but they do not automatically know the current state, structure, or relationships inside an enterprise database. This pre-prototype explores a first step toward connecting an LLM to structured, evolving knowledge stored in a graph database.

The server allows the LLM to:

1. Inspect the Neo4j database model.
2. Discover available entities, properties, and relationships.
3. Infer meaningful Cypher queries from the graph structure.
4. Execute read-only queries against the database.
5. Return grounded answers based on live graph data.

## Vision

The long-term goal of KAIROS is to become a middleware layer between agentic AI systems and evolving graph-based data sources.

In the full vision, KAIROS will support:

- Incremental reasoning over changing graph data.
- Reuse of intermediate query states.
- Caching-like mechanisms for repeated or structurally similar LLM queries.
- Integration with graph databases such as Neo4j and potentially other backends.
- Future support for distributed, scalable, and fault-tolerant graph reasoning.
- Cloud-neutral or on-premises deployments.

This repository represents the first practical step in that direction.

## Current Features

The current MCP server provides three main tools.

### 1. Discover database model

The server can inspect the connected Neo4j database and return:

- Node labels.
- Relationship types.
- Node properties.
- Relationship properties.
- Observed graph patterns.
- Example nodes.

This helps the LLM understand the data model before producing a Cypher query.

### 2. Execute read-only Cypher queries

The server exposes a generic query execution tool for read-only Cypher queries.

To reduce risk, the service rejects queries containing write or administrative operations such as:

- `CREATE`
- `MERGE`
- `DELETE`
- `DETACH DELETE`
- `SET`
- `REMOVE`
- `DROP`
- `ALTER`
- `LOAD CSV`

The service also applies a maximum result limit to avoid returning excessively large result sets.

> Note: This validation is only a first safety layer. For production use, the Neo4j connection should also use a dedicated read-only database user.

### 3. Telecom query examples

The server includes example business questions and Cypher templates for a telecom operator scenario.

Example questions include:

- Which customers are affected by open incidents?
- Which services depend on a given router or cell tower?
- Which enterprise customers are at churn risk?
- Which subscriptions use a specific service?
- Which devices are connected to 5G infrastructure?

## Example Domain

The sample dataset models a simplified telecom operator inspired by Swisscom.

The graph contains entities such as:

- Customers
- Plans
- Subscriptions
- Services
- Devices
- Cell towers
- Routers
- Data centers
- Incidents
- Support tickets
- Cities

And relationships such as:

- Customers subscribe to subscriptions.
- Subscriptions use plans and services.
- Devices connect to towers or routers.
- Services are delivered by infrastructure.
- Incidents affect services and infrastructure.
- Customers have support tickets.

This creates a meaningful graph for testing LLM-driven reasoning over enterprise-style operational data.

## Architecture

At this stage, the architecture is simple:

```text
Claude Desktop / MCP Client
          |
          | MCP over stdio
          v
Spring Boot MCP Server
          |
          | Neo4jClient
          v
Neo4j Graph Database
```

The LLM first calls the schema discovery tool. Based on the returned labels, properties, and relationship patterns, it generates a read-only Cypher query. The MCP server validates and executes the query, then returns the result to the LLM.

## Main Java Components

### `McpServerApplication`

The Spring Boot entry point. It registers the Neo4j graph service as an MCP tool provider.

### `Neo4jGraphService`

The main service exposing Neo4j functionality to the LLM.

It provides:

- `discoverDatabaseModel()`
- `executeReadOnlyCypherQuery(String cypher, int maxRows)`
- `getTelecomQueryExamples()`

## Requirements

- Java 17 or newer.
- Maven, or the Maven wrapper included in the repository.
- Neo4j running locally or remotely.
- Claude Desktop with MCP support.

## Neo4j Configuration

The Neo4j connection is configured in `src/main/resources/application.yml`.

For local development:

```yaml
spring:
  main:
    web-application-type: none

  ai:
    mcp:
      server:
        stdio: true
        name: kairos-neo4j
        version: 0.0.1

  neo4j:
    uri: bolt://localhost:7687
    authentication:
      username: neo4j
      password: password123

logging:
  pattern:
    console:
```

The important part for Claude Desktop is:

```yaml
spring:
  ai:
    mcp:
      server:
        stdio: true
```

Claude Desktop starts local MCP servers as subprocesses and communicates with them over standard input and standard output. For this reason, the server should run in stdio mode.

The empty logging console pattern is also intentional:

```yaml
logging:
  pattern:
    console:
```

For stdio-based MCP servers, regular application logs should not be written to standard output because they can interfere with MCP protocol messages.

You can also override the Neo4j settings from the Claude Desktop config using environment variables instead of hardcoding credentials in `application.yml`.

## Running Neo4j Locally

One simple option is to run Neo4j with Docker:

```bash
docker run \
  --name kairos-neo4j \
  -p 7474:7474 \
  -p 7687:7687 \
  -e NEO4J_AUTH=neo4j/password123 \
  neo4j:latest
```

Then open Neo4j Browser at:

```text
http://localhost:7474
```

Use the provided Cypher setup script to create the telecom sample graph.

## Build and Install with Maven

From the project root, build and install the project using Maven.

Using the Maven wrapper:

```bash
./mvnw clean install -DskipTests
```

Or, if Maven is installed globally:

```bash
mvn clean install -DskipTests
```

This creates the executable Spring Boot jar in:

```text
target/demo-0.0.1-KAIROS-SNAPSHOT.jar
```

The `install` goal also installs the artifact into your local Maven repository, but Claude Desktop should point to the built executable jar under `target/`.

You can verify that the jar exists with:

```bash
ls target/*.jar
```

On Windows PowerShell:

```powershell
Get-ChildItem target\*.jar
```

## Connect to Claude Desktop

Claude Desktop reads local MCP server definitions from `claude_desktop_config.json`.

Open Claude Desktop, then go to:

```text
Claude > Settings > Developer > Edit Config
```

The config file is usually located at:

```text
macOS:   ~/Library/Application Support/Claude/claude_desktop_config.json
Windows: %APPDATA%\Claude\claude_desktop_config.json
```

Add this server configuration.

### macOS / Linux example

Replace `/absolute/path/to/your/project` with the real absolute path to this repository.

```json
{
  "mcpServers": {
    "kairos-neo4j": {
      "command": "java",
      "args": [
        "-jar",
        "/absolute/path/to/your/project/target/demo-0.0.1-KAIROS-SNAPSHOT.jar"
      ],
      ...
    }
  }
}
```

If Claude Desktop cannot find `java`, use the absolute path to Java instead:

```json
{
  "mcpServers": {
    "kairos-neo4j": {
      "command": "/usr/bin/java",
      "args": [
        "-jar",
        "/absolute/path/to/your/project/target/demo-0.0.1-KAIROS-SNAPSHOT.jar"
      ],
      ...
    }
  }
}
```

### Windows example

Replace the path with the real absolute path to your built jar.

```json
{
  "mcpServers": {
    "kairos-neo4j": {
      "command": "java",
      "args": [
        "-jar",
        "C:\\Users\\YOUR_USER\\path\\to\\project\\target\\demo-0.0.1-KAIROS-SNAPSHOT.jar"
      ],
      ...
    }
  }
}
```

On Windows, remember that JSON paths need escaped backslashes, so use `\\` instead of `\`.

## Restart Claude Desktop

After editing `claude_desktop_config.json`, fully quit and restart Claude Desktop.

When the server loads correctly, Claude Desktop should show the MCP/tools indicator in the chat interface. The available tools should include:

- `discoverDatabaseModel`
- `executeReadOnlyCypherQuery`
- `getTelecomQueryExamples`

## Example Claude Prompts

After the MCP server is connected, try prompts such as:

```text
Use the Kairos Neo4j tools to discover the graph model.
```

```text
Which customers are affected by open incidents?
```

```text
Which enterprise customers depend on degraded infrastructure?
```

```text
Find customers at churn risk and explain why they may need attention.
```

The expected tool flow is:

1. Claude calls `discoverDatabaseModel()`.
2. Claude infers the relevant graph traversal.
3. Claude calls `executeReadOnlyCypherQuery(...)`.
4. Claude summarizes the result in natural language.

## Troubleshooting Claude Desktop

### Server does not appear in Claude

Check the following:

1. The jar was built successfully.
2. The path in `claude_desktop_config.json` is absolute.
3. The JSON syntax is valid.
4. Java 17 or newer is available to Claude Desktop.
5. Neo4j is running and reachable.
6. Claude Desktop was fully restarted after editing the config.

### Check Claude MCP logs

On macOS:

```bash
tail -n 50 -f ~/Library/Logs/Claude/mcp*.log
```

On Windows, logs are usually under:

```text
%APPDATA%\Claude\logs
```

Look for a log file related to `kairos-neo4j`.

### Test Java manually

Run:

```bash
java -version
```

Then verify the jar exists:

```bash
ls target/demo-0.0.1-KAIROS-SNAPSHOT.jar
```

On Windows PowerShell:

```powershell
java -version
Get-ChildItem target\demo-0.0.1-KAIROS-SNAPSHOT.jar
```

### Neo4j connection errors

Verify that Neo4j is running:

```bash
docker ps
```

And check that the credentials in Claude Desktop match the Neo4j credentials:

```text
username: neo4j
password: password123
```

### Important stdio note

Do not configure this server as an HTTP server in Claude Desktop. This pre-prototype is intended to be launched locally by Claude Desktop using stdio.

Claude Desktop starts the command defined in `claude_desktop_config.json`, passes the listed arguments, and communicates with the MCP server through that process.

## Development Run

For development outside Claude Desktop, you can still run:

```bash
./mvnw spring-boot:run
```

or:

```bash
mvn spring-boot:run
```

However, for Claude Desktop integration, prefer the built jar:

```bash
./mvnw clean install -DskipTests
```

and configure Claude Desktop to run:

```bash
java -jar target/demo-0.0.1-KAIROS-SNAPSHOT.jar
```

## Current Limitations

This is a pre-prototype and does not yet implement the full KAIROS vision.

Current limitations include:

- No incremental query processing yet.
- No distributed graph storage layer.
- No caching or reuse of intermediate query states.
- No multi-backend support beyond Neo4j.
- Basic read-only query validation only.
- No authentication or authorization layer at the MCP level.
- No benchmarking or performance evaluation yet.

## Roadmap Toward KAIROS

Planned future directions include:

- Add incremental query handling.
- Reuse intermediate results across similar LLM queries.
- Add a state/cache subsystem.
- Support dynamic graph updates.
- Add connectors for additional data sources.
- Evaluate latency, throughput, and correctness under realistic workloads.
- Explore distributed deployment and fault-tolerant execution.

## Status

This repository is an experimental pre-prototype. Its purpose is to validate the basic interaction pattern between:

- an LLM or agentic AI system,
- an MCP server,
- and a graph database.

It should be treated as a foundation for experimentation, not as a production-ready system.
