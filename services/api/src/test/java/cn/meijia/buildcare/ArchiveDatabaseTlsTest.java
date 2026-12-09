package cn.meijia.buildcare;

import java.nio.file.Path;
import java.util.*;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ArchiveDatabaseTlsTest {
    static Map<String,String> valid(){
        return new HashMap<>(Map.of("ARCHIVE_DB_HOST","mysql","ARCHIVE_DB_USERNAME","buildcare_archive","ARCHIVE_DB_PASSWORD","fixture-only","ARCHIVE_DB_TRUSTSTORE_FILE","/etc/buildcare/db-truststore.p12"));
    }
    @Test void trustIsLimitedToJdbcAndCannotFallBack(){
        var dataSource=ArchiveWorkerRuntime.databaseDataSource(valid());
        var properties=dataSource.getConnectionProperties();
        assertEquals("file:///etc/buildcare/db-truststore.p12",properties.getProperty("trustCertificateKeyStoreUrl"));
        assertEquals("PKCS12",properties.getProperty("trustCertificateKeyStoreType"));
        assertEquals("changeit",properties.getProperty("trustCertificateKeyStorePassword"));
        assertEquals("false",properties.getProperty("fallbackToSystemTrustStore"));
        assertTrue(dataSource.getUrl().contains("sslMode=VERIFY_IDENTITY&allowPublicKeyRetrieval=false"));
        assertFalse(dataSource.getUrl().contains("fixture-only"));
    }
    @Test void defaultHttpsContextAndSystemPropertiesStayUnchanged()throws Exception{
        var context=SSLContext.getDefault();
        var factory=javax.net.ssl.HttpsURLConnection.getDefaultSSLSocketFactory();
        var keys=List.of("javax.net.ssl.trustStore","javax.net.ssl.trustStoreType","javax.net.ssl.trustStorePassword","javax.net.ssl.keyStore");
        Map<String,String> before=new HashMap<>();
        keys.forEach(key->before.put(key,System.getProperty(key)));
        ArchiveWorkerRuntime.databaseDataSource(valid());
        assertSame(context,SSLContext.getDefault());
        assertSame(factory,javax.net.ssl.HttpsURLConnection.getDefaultSSLSocketFactory());
        keys.forEach(key->assertEquals(before.get(key),System.getProperty(key),key));
    }
    @Test void fileUriEncodesUnicodeAndQueryCharacters(){
        var env=valid();env.put("ARCHIVE_DB_TRUSTSTORE_FILE","/etc/工程 整改/db?#&.p12");
        String uri=ArchiveWorkerRuntime.databaseDataSource(env).getConnectionProperties().getProperty("trustCertificateKeyStoreUrl");
        assertEquals(Path.of(env.get("ARCHIVE_DB_TRUSTSTORE_FILE")).toUri().toASCIIString(),uri);
        assertFalse(uri.contains("?"));assertFalse(uri.contains("#"));assertFalse(uri.contains("工程"));
    }
    @Test void missingTruststoreFailsClosed(){
        var env=valid();env.remove("ARCHIVE_DB_TRUSTSTORE_FILE");
        assertThrows(IllegalArgumentException.class,()->ArchiveWorkerRuntime.databaseDataSource(env));
    }
    @Test void invalidTruststorePathsAreRejected(){
        for(String path:List.of("relative.p12","https://example.test/db.p12","/etc/../db.p12","/etc/./db.p12","/etc/db\\evil.p12","/etc/db\n.p12","/etc/db\r.p12","/etc/db\t.p12")){
            var env=valid();env.put("ARCHIVE_DB_TRUSTSTORE_FILE",path);
            assertThrows(IllegalArgumentException.class,()->ArchiveWorkerRuntime.databaseDataSource(env),path);
        }
    }
    @Test void weakerTlsModesAreRejected(){
        for(String mode:List.of("DISABLED","PREFERRED","REQUIRED","VERIFY_CA","verify_identity")){
            var env=valid();env.put("ARCHIVE_DB_SSL_MODE",mode);
            assertThrows(IllegalArgumentException.class,()->ArchiveWorkerRuntime.databaseDataSource(env));
        }
    }
    @Test void hostAndPortCannotInjectJdbcOptions(){
        for(var pair:List.of(Map.entry("ARCHIVE_DB_HOST","mysql/nux_buildcare?sslMode=DISABLED"),Map.entry("ARCHIVE_DB_HOST","mysql:3306"),Map.entry("ARCHIVE_DB_PORT","3306&sslMode=DISABLED"),Map.entry("ARCHIVE_DB_PORT","65536"),Map.entry("ARCHIVE_DB_PORT","0"))){
            var env=valid();env.put(pair.getKey(),pair.getValue());
            assertThrows(IllegalArgumentException.class,()->ArchiveWorkerRuntime.databaseDataSource(env));
        }
    }
    @Test void databaseAndIdentityRemainDedicated(){
        for(var pair:List.of(Map.entry("ARCHIVE_DB_DATABASE","other_project"),Map.entry("ARCHIVE_DB_USERNAME","root"))){
            var env=valid();env.put(pair.getKey(),pair.getValue());
            assertThrows(IllegalArgumentException.class,()->ArchiveWorkerRuntime.databaseDataSource(env));
        }
    }
}
