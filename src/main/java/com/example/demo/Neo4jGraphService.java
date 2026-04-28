package com.example.demo;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Service;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
    Neo4jGraphService is the class that exposes Neo4j capabilities as MCP tools for the LLM.

    Its job is basically:
        Let the LLM understand the database model
        Let the LLM execute safe read-only Cypher queries
        Provide a few telecom-oriented query examples

    This is a Spring service. Spring will automatically create an instance of it and inject its dependencies.
    Because McpServerApplication registers this object as a tool provider, every method annotated with @Tool becomes available to the MCP client / LLM.

    So the LLM will see tools like:
        discoverDatabaseModel
        executeReadOnlyCypherQuery
        getTelecomQueryExamples

    Neo4jClient is Spring Data Neo4j’s lower-level client for executing Cypher queries.
    Instead of defining repositories or domain entities, this service uses raw Cypher, which is ideal for an MCP server because the LLM can dynamically inspect the graph and produce queries.

 */
@Service
public class Neo4jGraphService {

    private static final int DEFAULT_MAX_ROWS = 50;
    private static final int ABSOLUTE_MAX_ROWS = 500;

    // This regular expression blocks Cypher commands that can modify the database or perform administrative operations.
    // This matters because the generic query tool allows the LLM to send arbitrary Cypher. Without this protection, the LLM could accidentally modify or delete data.
    // This is not perfect security, but it is a good first layer. For production, I would also recommend using a Neo4j user with read-only permissions.
    private static final Pattern WRITE_OR_ADMIN_PATTERN = Pattern.compile(
            "\\b(" +
                    "CREATE|" +
                    "MERGE|" +
                    "DELETE|" +
                    "DETACH|" +
                    "SET|" +
                    "REMOVE|" +
                    "DROP|" +
                    "ALTER|" +
                    "LOAD\\s+CSV" +
                    ")\\b|" +
                    "\\bCALL\\s+(" +
                    "dbms\\.|" +
                    "db\\.create|" +
                    "db\\.index|" +
                    "apoc\\.create|" +
                    "apoc\\.merge|" +
                    "apoc\\.refactor|" +
                    "apoc\\.periodic" +
                    ")",
            Pattern.CASE_INSENSITIVE
    );

    private final Neo4jClient neo4jClient;

    public Neo4jGraphService(Neo4jClient neo4jClient) {
        this.neo4jClient = neo4jClient;
    }


    /**
    This is probably the most important method.
    The idea is: before the LLM writes Cypher, it needs to know what exists in the graph.

    It collects:
        node labels
        relationship types
        node properties
        relationship properties
        relationship patterns
        example nodes
        LLM instructions

    Then it returns everything as a Map<String, Object>.
    */
    @Tool(description = """
            Discover the Neo4j database model.

            Use this tool before generating Cypher queries. It returns:
            - node labels and their properties
            - relationship types and their properties
            - observed relationships between node labels
            - counts of nodes by label
            - counts of relationships by type

            This helps the LLM understand the graph structure before creating queries.
            """)
    public Map<String, Object> discoverDatabaseModel() {
        Collection<Map<String, Object>> nodeLabels = neo4jClient.query("""
                CALL db.labels() YIELD label
                CALL {
                    WITH label
                    MATCH (n)
                    WHERE label IN labels(n)
                    RETURN count(n) AS count
                }
                RETURN label, count
                ORDER BY label
                """)
                .fetch()
                .all();

        Collection<Map<String, Object>> relationshipTypes = neo4jClient.query("""
                CALL db.relationshipTypes() YIELD relationshipType
                CALL {
                    WITH relationshipType
                    MATCH ()-[r]->()
                    WHERE type(r) = relationshipType
                    RETURN count(r) AS count
                }
                RETURN relationshipType, count
                ORDER BY relationshipType
                """)
                .fetch()
                .all();

        Collection<Map<String, Object>> nodeProperties = neo4jClient.query("""
                CALL db.schema.nodeTypeProperties()
                YIELD nodeType, propertyName, propertyTypes, mandatory
                RETURN
                    nodeType,
                    collect({
                        propertyName: propertyName,
                        propertyTypes: propertyTypes,
                        mandatory: mandatory
                    }) AS properties
                ORDER BY nodeType
                """)
                .fetch()
                .all();

        Collection<Map<String, Object>> relationshipProperties = neo4jClient.query("""
                CALL db.schema.relTypeProperties()
                YIELD relType, propertyName, propertyTypes, mandatory
                RETURN
                    relType,
                    collect({
                        propertyName: propertyName,
                        propertyTypes: propertyTypes,
                        mandatory: mandatory
                    }) AS properties
                ORDER BY relType
                """)
                .fetch()
                .all();

        Collection<Map<String, Object>> relationshipPatterns = neo4jClient.query("""
                MATCH (source)-[relationship]->(target)
                RETURN
                    labels(source) AS sourceLabels,
                    type(relationship) AS relationshipType,
                    labels(target) AS targetLabels,
                    count(*) AS count
                ORDER BY relationshipType, count DESC
                LIMIT 250
                """)
                .fetch()
                .all();

        Collection<Map<String, Object>> exampleNodes = neo4jClient.query("""
                MATCH (n)
                WITH labels(n) AS labels, properties(n) AS properties
                RETURN labels, properties
                LIMIT 25
                """)
                .fetch()
                .all();

        return Map.of(
                "nodeLabels", nodeLabels,
                "relationshipTypes", relationshipTypes,
                "nodeProperties", nodeProperties,
                "relationshipProperties", relationshipProperties,
                "relationshipPatterns", relationshipPatterns,
                "exampleNodes", exampleNodes,
                "instructionsForLLM", List.of(
                        "First inspect nodeLabels, relationshipTypes, nodeProperties, relationshipProperties and relationshipPatterns.",
                        "Use relationshipPatterns to infer valid traversals.",
                        "Generate read-only Cypher only.",
                        "Prefer explicit labels and relationship types.",
                        "Return concise business-friendly results, not entire nodes unless necessary.",
                        "Use LIMIT unless the user explicitly needs a larger result set."
                )
        );
    }


    /*
        This is the generic query execution method.
        The LLM sends a Cypher query, and the server executes it.

        Example input from the LLM:
        MATCH (c:Customer)-[:SUBSCRIBES_TO]->(:Subscription)-[:USES_SERVICE]->(s:Service)
        RETURN c.name AS customer, collect(s.name) AS services

        The method returns the query results.

    */
    @Tool(description = """
            Execute a generic read-only Cypher query against Neo4j.

            Use this after discovering the database model with discoverDatabaseModel.
            This tool rejects write/admin Cypher commands such as CREATE, MERGE, DELETE, SET, REMOVE, DROP and ALTER.
            Use it for MATCH, OPTIONAL MATCH, RETURN, WITH, UNWIND, SHOW, and safe read-only CALL queries.
            """)
    public Map<String, Object> executeReadOnlyCypherQuery(
            @ToolParam(description = "Read-only Cypher query to execute. Do not include CREATE, MERGE, DELETE, SET, REMOVE, DROP or ALTER.") String cypher,
            @ToolParam(description = "Maximum number of rows to return. Use 50 by default. Maximum allowed is 500.") int maxRows) {

        String cleanedCypher = normalizeCypher(cypher);
        validateReadOnlyCypher(cleanedCypher);

        int safeLimit = normalizeLimit(maxRows);

        String limitedQuery = """
                CALL {
                %s
                }
                RETURN *
                LIMIT %d
                """.formatted(cleanedCypher, safeLimit);

        Collection<Map<String, Object>> rows = neo4jClient.query(limitedQuery)
                .fetch()
                .all();

        return Map.of(
                "query", cleanedCypher,
                "maxRows", safeLimit,
                "rowCount", rows.size(),
                "rows", rows
        );
    }


    /*
        This method does not query Neo4j.

        It just returns useful examples.
        The goal is to guide the LLM toward better query generation.

        It returns example business questions such as:
        Which customers have open high-priority incidents?
        Which services are affected by a network incident?
        Which customers are at churn risk?
        Which enterprise customers depend on a specific router, tower or data center?

        And it gives Cypher templates.
    */
    @Tool(description = """
            Get example business questions and Cypher query templates for a telecom operator graph database.

            Use this tool to understand the kinds of questions this Neo4j model is designed to answer.
            """)
    public Map<String, Object> getTelecomQueryExamples() {
        return Map.of(
                "exampleQuestions", List.of(
                        "Which customers have open high-priority incidents?",
                        "Which services are affected by a network incident?",
                        "Which cell towers serve a specific customer?",
                        "Which customers use a given subscription plan?",
                        "Which customers are at churn risk?",
                        "Which devices are connected to 5G services?",
                        "What infrastructure supports a customer service?",
                        "Which enterprise customers depend on a specific router, tower or data center?"
                ),
                "cypherTemplates", List.of(
                        Map.of(
                                "question", "Find open incidents affecting a customer",
                                "cypher", """
                                        MATCH (c:Customer)-[:SUBSCRIBES_TO]->(:Subscription)-[:USES_SERVICE]->(s:Service)
                                        MATCH (s)<-[:AFFECTS]-(i:Incident {status: 'OPEN'})
                                        WHERE toLower(c.name) CONTAINS toLower('customer name here')
                                        RETURN c.name AS customer, s.name AS affectedService, i.id AS incidentId, i.severity AS severity, i.summary AS summary
                                        ORDER BY severity, incidentId
                                        LIMIT 25
                                        """
                        ),
                        Map.of(
                                "question", "Find infrastructure supporting a customer service",
                                "cypher", """
                                        MATCH (c:Customer)-[:SUBSCRIBES_TO]->(:Subscription)-[:USES_SERVICE]->(s:Service)
                                        OPTIONAL MATCH (s)-[:DELIVERED_BY]->(tower:CellTower)
                                        OPTIONAL MATCH (tower)-[:CONNECTED_TO]->(router:Router)
                                        OPTIONAL MATCH (router)-[:LOCATED_IN]->(dc:DataCenter)
                                        WHERE toLower(c.name) CONTAINS toLower('customer name here')
                                        RETURN c.name AS customer, s.name AS service, tower.name AS tower, router.name AS router, dc.name AS dataCenter
                                        LIMIT 50
                                        """
                        ),
                        Map.of(
                                "question", "Find customers at churn risk",
                                "cypher", """
                                        MATCH (c:Customer)
                                        OPTIONAL MATCH (c)-[:HAS_TICKET]->(t:SupportTicket)
                                        WITH c, count(t) AS ticketCount, avg(t.satisfactionScore) AS avgSatisfaction
                                        WHERE c.churnRisk = 'HIGH' OR ticketCount >= 2 OR avgSatisfaction < 3
                                        RETURN c.name AS customer, c.segment AS segment, c.churnRisk AS churnRisk, ticketCount, avgSatisfaction
                                        ORDER BY ticketCount DESC, avgSatisfaction ASC
                                        LIMIT 50
                                        """
                        )
                )
        );
    }




    /*
    Helper methods for query normalization and validation.
    */
    private String normalizeCypher(String cypher) {
        if (cypher == null || cypher.isBlank()) {
            throw new IllegalArgumentException("Cypher query must not be empty.");
        }

        String cleaned = cypher.trim();

        while (cleaned.endsWith(";")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }

        return cleaned;
    }

    private void validateReadOnlyCypher(String cypher) {
        String normalized = cypher.trim().toLowerCase(Locale.ROOT);

        boolean startsWithReadOnlyKeyword =
                normalized.startsWith("match ")
                        || normalized.startsWith("optional match ")
                        || normalized.startsWith("return ")
                        || normalized.startsWith("with ")
                        || normalized.startsWith("unwind ")
                        || normalized.startsWith("call ")
                        || normalized.startsWith("show ");

        if (!startsWithReadOnlyKeyword) {
            throw new IllegalArgumentException(
                    "Only read-only Cypher queries are allowed. Start the query with MATCH, OPTIONAL MATCH, RETURN, WITH, UNWIND, CALL or SHOW."
            );
        }

        if (WRITE_OR_ADMIN_PATTERN.matcher(cypher).find()) {
            throw new IllegalArgumentException(
                    "This query appears to contain write/admin operations. Only read-only Cypher queries are allowed."
            );
        }
    }

    private int normalizeLimit(int maxRows) {
        if (maxRows <= 0) {
            return DEFAULT_MAX_ROWS;
        }

        return Math.min(maxRows, ABSOLUTE_MAX_ROWS);
    }
}