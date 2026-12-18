import java.util.Map;
import org.flywaydb.core.Flyway;
import org.jooq.codegen.GenerationTool;
import org.jooq.meta.jaxb.Configuration;
import org.jooq.meta.jaxb.Database;
import org.jooq.meta.jaxb.Generate;
import org.jooq.meta.jaxb.Generator;
import org.jooq.meta.jaxb.Jdbc;
import org.jooq.meta.jaxb.Target;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Regenerates the jOOQ classes from the Flyway migrations.
 *
 * <p>Starts a throwaway Postgres, applies every migration, and generates from the resulting
 * schema. Run through Maven (it supplies the classpath):
 *
 * <pre>./mvnw -Pcodegen -pl opengacha-persistence -am compile</pre>
 *
 * <p>Arguments: the migrations directory and the output directory.
 */
public class JooqCodegen {

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("Usage: JooqCodegen <migrations-dir> <output-dir>");
        }
        String migrations = args[0];
        String output = args[1];

        try (PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:18"))) {
            postgres.start();

            Flyway.configure()
                    .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .locations("filesystem:" + migrations)
                    .placeholders(Map.of("approle", "opengacha_app"))
                    .load()
                    .migrate();

            GenerationTool.generate(new Configuration()
                    .withJdbc(new Jdbc()
                            .withUrl(postgres.getJdbcUrl())
                            .withUser(postgres.getUsername())
                            .withPassword(postgres.getPassword()))
                    .withGenerator(new Generator()
                            .withDatabase(new Database()
                                    .withName("org.jooq.meta.postgres.PostgresDatabase")
                                    .withInputSchema("public")
                                    .withOutputSchemaToDefault(true)
                                    .withExcludes("flyway_schema_history"))
                            .withGenerate(new Generate()
                                    // No timestamps or versions in the output, so it only changes with the schema
                                    .withGeneratedAnnotation(false))
                            .withTarget(new Target()
                                    .withPackageName("org.opengacha.persistence.jooq")
                                    .withDirectory(output))));
        }
    }
}
