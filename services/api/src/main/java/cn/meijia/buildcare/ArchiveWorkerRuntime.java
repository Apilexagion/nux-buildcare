package cn.meijia.buildcare;

import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import java.util.regex.*;
import org.springframework.core.env.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;

/** 无SpringApplication/组件扫描/HTTP/Flyway；只组装归档所需能力。 */
final class ArchiveWorkerRuntime {
    /** 精确到列的权限；每次修改worker SQL都必须同步审阅此清单。 */
    static final Map<String,Map<String,Set<String>>> REQUIRED=Map.of(
            "files",Map.of(
                    "SELECT",columns("id,project_id,storage_version,byte_size,sha256,storage_state,wedrive_file_id,thumbnail_ready,preview_ready,created_at"),
                    "UPDATE",columns("storage_state")),
            "file_archive_objects",Map.of(
                    "SELECT",columns("id,file_id,project_id,storage_version,variant,byte_size,sha256,archive_state,receipt_id"),
                    "INSERT",columns("id,file_id,project_id,storage_version,variant,byte_size,sha256"),
                    "UPDATE",columns("archive_state,receipt_id")),
            "file_archive_jobs",Map.of(
                    "SELECT",columns("object_id,job_state,attempt_count,lease_owner,lease_until,next_attempt_at,updated_at"),
                    "INSERT",columns("object_id"),
                    "UPDATE",columns("job_state,attempt_count,lease_owner,lease_until,next_attempt_at,last_error")),
            "file_archive_receipts",Map.of(
                    "SELECT",columns("id,object_id,lease_owner,manifest_sha256"),
                    "INSERT",columns("id,object_id,file_id,project_id,storage_version,variant,byte_size,sha256,object_key,lease_owner,manifest_key,manifest_sha256,storage_kind,nas_verified,mount_fingerprint,verified_at,recovered")),
            "file_archive_events",Map.of("INSERT",columns("file_id,object_id,action,lease_owner,error_code")),
            "flyway_schema_history",Map.of("SELECT",columns("version,success,script")));
    private static Set<String> columns(String csv){return Set.of(csv.split(","));}
    static ArchiveWorkerLoop open(ArchiveWorkerSettings settings,Map<String,String> env)throws Exception {
        Clock clock=Clock.systemUTC();
        var store=NasArchiveRuntime.openStore(settings,clock).orElseThrow(ArchiveWorkerSettings::invalid);
        var dataSource=databaseDataSource(env);var jdbc=new JdbcTemplate(dataSource);jdbc.setQueryTimeout(10);
        validateGrants(jdbc.queryForObject("SELECT DATABASE()",String.class),jdbc.queryForObject("SELECT CURRENT_ROLE()",String.class),jdbc.queryForList("SHOW GRANTS FOR CURRENT_USER()",String.class));
        if(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version='10' AND success=TRUE AND script='V10__archive_objects_leases_and_receipts.sql'",Integer.class)!=1)throw new IllegalStateException("ARCHIVE_SCHEMA_UNAVAILABLE");
        if(!"production".equals(env.get("P0_ENVIRONMENT")))throw ArchiveWorkerSettings.invalid();
        P0Settings p0=new P0Settings("production",env.get("P0_PUBLIC_BASE_URL"),300,env.get("P0_EGRESS_PROXY_HOST"),integer(env.get("P0_EGRESS_PROXY_PORT")),
                new P0Settings.Wecom(env.get("WECOM_CORP_ID"),env.get("WECOM_AGENT_ID"),env.get("WECOM_SECRET"),null),null,new P0Settings.Wedrive(env.get("WEDRIVE_SPACE_ID")));
        p0.validateNetworkConfiguration();
        String files=ArchiveWorkerSettings.required(env,"FILES_STORAGE_ROOT");Path filesPath=Path.of(files);
        if(!files.startsWith("/")||!filesPath.isAbsolute()||!filesPath.equals(filesPath.normalize())||files.contains("\\"))throw ArchiveWorkerSettings.invalid();
        StandardEnvironment environment=new StandardEnvironment();environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addFirst(new MapPropertySource("archive-explicit",new HashMap<>(env)));
        FileSettings fileSettings=new FileSettings(environment,p0);TencentWeDriveGateway gateway=new TencentWeDriveGateway(fileSettings,p0,clock);
        if(!gateway.configured())throw ArchiveWorkerSettings.invalid();
        var coordinator=new FileArchiveCoordinator(jdbc,new TransactionTemplate(new DataSourceTransactionManager(dataSource)),new StoredFileArchiveSources(new FileStore(fileSettings),gateway),new NasFileArchiveTarget(store),settings.leaseSeconds());
        return new ArchiveWorkerLoop(ArchiveWorkerLoop.coordinator(coordinator),settings,clock);
    }
    /** 信任库仅交给Connector/J，不改JVM默认SSLContext或公网HTTPS信任。 */
    static DriverManagerDataSource databaseDataSource(Map<String,String> env) {
        String host=ArchiveWorkerSettings.required(env,"ARCHIVE_DB_HOST");
        if(!host.matches("[A-Za-z0-9](?:[A-Za-z0-9.-]{0,251}[A-Za-z0-9])?"))throw ArchiveWorkerSettings.invalid();
        String port=env.getOrDefault("ARCHIVE_DB_PORT","3306");
        if(!port.matches("[1-9][0-9]{0,4}")||Integer.parseInt(port)>65535)throw ArchiveWorkerSettings.invalid();
        String user=ArchiveWorkerSettings.required(env,"ARCHIVE_DB_USERNAME"),password=ArchiveWorkerSettings.required(env,"ARCHIVE_DB_PASSWORD");
        if(!"buildcare_archive".equals(user)||!"nux_buildcare".equals(env.getOrDefault("ARCHIVE_DB_DATABASE","nux_buildcare")))throw ArchiveWorkerSettings.invalid();
        if(!"VERIFY_IDENTITY".equals(env.getOrDefault("ARCHIVE_DB_SSL_MODE","VERIFY_IDENTITY")))throw ArchiveWorkerSettings.invalid();
        String jdbcUrl="jdbc:mysql://"+host+":"+port+"/nux_buildcare?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&connectTimeout=5000&socketTimeout=10000&sslMode=VERIFY_IDENTITY&allowPublicKeyRetrieval=false";
        String truststore=ArchiveWorkerSettings.required(env,"ARCHIVE_DB_TRUSTSTORE_FILE");
        if(!truststore.startsWith("/")||truststore.contains("\\")||truststore.chars().anyMatch(c->Character.isISOControl(c)))throw ArchiveWorkerSettings.invalid();
        Path trustPath=Path.of(truststore);
        if(!trustPath.isAbsolute()||!trustPath.equals(trustPath.normalize()))throw ArchiveWorkerSettings.invalid();
        Properties properties=new Properties();
        properties.setProperty("trustCertificateKeyStoreUrl",trustPath.toUri().toASCIIString());
        properties.setProperty("trustCertificateKeyStoreType","PKCS12");
        properties.setProperty("trustCertificateKeyStorePassword","changeit");
        properties.setProperty("fallbackToSystemTrustStore","false");
        var dataSource=new DriverManagerDataSource(jdbcUrl,user,password);
        dataSource.setConnectionProperties(properties);
        return dataSource;
    }
    static void validateGrants(String database,String roles,List<String> grants) {
        if(!"nux_buildcare".equals(database)||!"NONE".equals(roles)||grants==null||grants.isEmpty())throw unsafe();
        Map<String,Map<String,Set<String>>> actual=new HashMap<>();Pattern pattern=Pattern.compile("^GRANT (.+) ON `nux_buildcare`\\.`([a-z0-9_]+)` TO .+$");
        for(String grant:grants){
            if(grant==null||grant.contains("WITH GRANT OPTION")||grant.contains("\n"))throw unsafe();
            if(grant.matches("GRANT USAGE ON \\*\\.\\* TO .+"))continue;
            Matcher matcher=pattern.matcher(grant);if(!matcher.matches()||!REQUIRED.containsKey(matcher.group(2)))throw unsafe();
            String table=matcher.group(2);
            for(String clause:splitPrivileges(matcher.group(1))){
                Matcher privilege=Pattern.compile("^([A-Z]+) \\(`([^`]+(?:`, `[^`]+)*)`\\)$").matcher(clause);
                if(!privilege.matches())throw unsafe();
                String name=privilege.group(1);Set<String> allowed=REQUIRED.get(table).get(name);
                if(allowed==null)throw unsafe();
                Set<String> granted=new HashSet<>();for(String column:privilege.group(2).split("`, `")){if(!column.matches("[a-z0-9_]+"))throw unsafe();granted.add(column);}
                if(granted.isEmpty())throw unsafe();
                actual.computeIfAbsent(table,k->new HashMap<>()).computeIfAbsent(name,k->new HashSet<>()).addAll(granted);
            }
        }
        if(!REQUIRED.equals(actual))throw unsafe();
    }
    /** 按顶层逗号切分SHOW GRANTS中的权限子句，保留列列表里的逗号。 */
    private static List<String> splitPrivileges(String source){
        List<String> clauses=new ArrayList<>();int depth=0,start=0;
        for(int i=0;i<source.length();i++){
            char c=source.charAt(i);if(c=='(')depth++;else if(c==')'){if(--depth<0)throw unsafe();}else if(c==','&&depth==0){clauses.add(source.substring(start,i).strip());start=i+1;}
        }
        if(depth!=0)throw unsafe();clauses.add(source.substring(start).strip());return clauses;
    }
    private static int integer(String raw){try{return Integer.parseInt(raw);}catch(RuntimeException ex){throw ArchiveWorkerSettings.invalid();}}
    private static IllegalStateException unsafe(){return new IllegalStateException("ARCHIVE_DATABASE_GRANTS_UNSAFE");}
}
