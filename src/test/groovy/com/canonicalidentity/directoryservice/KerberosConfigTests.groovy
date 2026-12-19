package com.canonicalidentity.directoryservice

import groovy.test.GroovyTestCase

import static groovy.test.GroovyAssert.shouldFail

import com.unboundid.ldap.sdk.GSSAPIBindRequest
import com.unboundid.ldap.sdk.LDAPException
import com.unboundid.ldap.sdk.ResultCode
import com.unboundid.ldap.sdk.SASLQualityOfProtection
import com.unboundid.ldap.sdk.SimpleBindRequest

/**
 * Tests turning a source's settings into its bind request. The in-memory
 * directory server has no Kerberos, so the Kerberos bind itself is tested
 * against a real Active Directory, not here.
 */
class KerberosConfigTests extends GroovyTestCase {

    def ds = new DirectoryService('conf/Config.groovy', false)

    /**
     * Adds a source named "kerberized" with the given kerberos map.
     * otherSettings go beside that map, e.g. a bindDN.
     */
    private void kerberosSource(Map kerberos, Map otherSettings=[:]) {
        ds.config.directoryservice.sources['kerberized'] = [
            address: 'dc1.corp.example.com', port: '389', useSSL: false, kerberos: kerberos
        ] + otherSettings
    }

    /**
     * A password, the default QoP (auth-conf only), and no ticket cache.
     */
    void testKerberosWithPassword() {
        kerberosSource([principal: 'svc-idms@CORP.EXAMPLE.COM', password: 'secret'])
        def request = ds.bindRequestForSource('kerberized')

        assertTrue request instanceof GSSAPIBindRequest
        assertEquals 'svc-idms@CORP.EXAMPLE.COM', request.authenticationID
        assertEquals 'secret', request.passwordString
        assertEquals([SASLQualityOfProtection.AUTH_CONF], request.allowedQoP)
        assertFalse request.useTicketCache()
        assertFalse request.requireCachedCredentials()
        assertFalse request.useKeyTab()
        assertEquals 'ldap', request.servicePrincipalProtocol
        assertFalse request.enableGSSAPIDebugging()
    }

    /**
     * A keytab instead of a password.
     */
    void testKerberosWithKeytab() {
        kerberosSource([principal: 'svc-idms@CORP.EXAMPLE.COM', keytab: '/etc/idms/svc.keytab'])
        def request = ds.bindRequestForSource('kerberized')

        assertTrue request.useKeyTab()
        assertEquals '/etc/idms/svc.keytab', request.keyTabPath
        assertNull request.passwordString
        assertFalse request.useTicketCache()
    }

    /**
     * Only a ticket cache: its credentials are required, as there is nothing
     * else to log in with.
     */
    void testKerberosWithTicketCache() {
        kerberosSource([principal: 'lr@CORP.EXAMPLE.COM', ticketCache: '/tmp/krb5cc_test'])
        def request = ds.bindRequestForSource('kerberized')

        assertTrue request.useTicketCache()
        assertTrue request.requireCachedCredentials()
        assertEquals '/tmp/krb5cc_test', request.ticketCachePath
    }

    /**
     * QoP can be a comma-separated string, and the other settings carry over.
     */
    void testKerberosOptions() {
        kerberosSource([principal: 'svc@CORP.EXAMPLE.COM', password: 'secret',
                        qop: 'auth-conf, auth-int', serverName: 'dc1.corp.example.com',
                        servicePrincipalProtocol: 'LDAP', debug: true])
        def request = ds.bindRequestForSource('kerberized')

        assertEquals([SASLQualityOfProtection.AUTH_CONF, SASLQualityOfProtection.AUTH_INT],
            request.allowedQoP)
        assertEquals 'LDAP', request.servicePrincipalProtocol
        assertTrue request.enableGSSAPIDebugging()
    }

    void testKerberosWithoutAPrincipalFails() {
        kerberosSource([password: 'secret'])
        def e = shouldFail(LDAPException) { ds.bindRequestForSource('kerberized') }
        assertEquals ResultCode.PARAM_ERROR, e.resultCode
    }

    void testKerberosWithoutCredentialsFails() {
        kerberosSource([principal: 'svc@CORP.EXAMPLE.COM'])
        def e = shouldFail(LDAPException) { ds.bindRequestForSource('kerberized') }
        assertEquals ResultCode.PARAM_ERROR, e.resultCode
    }

    void testKerberosWithAnUnknownQoPFails() {
        kerberosSource([principal: 'svc@CORP.EXAMPLE.COM', password: 'secret', qop: ['encrypted']])
        def e = shouldFail(LDAPException) { ds.bindRequestForSource('kerberized') }
        assertTrue e.message.contains("'encrypted'")
    }

    /**
     * Kerberos wins over a bindDN on the same source.
     */
    void testKerberosWinsOverBindDN() {
        kerberosSource([principal: 'svc@CORP.EXAMPLE.COM', password: 'secret'],
            [bindDN: 'cn=Directory Manager', bindPassword: 'password'])
        assertTrue ds.bindRequestForSource('kerberized') instanceof GSSAPIBindRequest
    }

    /**
     * Sources without Kerberos bind as before: with their bindDN, or not at all.
     */
    void testSimpleAndAnonymousSources() {
        def simple = ds.bindRequestForSource('directory')
        assertTrue simple instanceof SimpleBindRequest
        assertEquals 'cn=Directory Manager', simple.bindDN

        assertNull ds.bindRequestForSource('directoryAnonymousWithPool')
    }

    /**
     * Runs the closure, then puts java.security.krb5.conf back as it was.
     */
    private void keepingKrb5Conf(Closure work) {
        String before = System.getProperty('java.security.krb5.conf')
        try {
            work()
        }
        finally {
            if (before == null) {
                System.clearProperty('java.security.krb5.conf')
            }
            else {
                System.setProperty('java.security.krb5.conf', before)
            }
        }
    }

    /**
     * A Kerberos source's krb5Conf sets Java's krb5.conf system property.
     */
    void testKrb5Conf() {
        keepingKrb5Conf {
            kerberosSource([principal: 'svc@CORP.EXAMPLE.COM', password: 'secret',
                            krb5Conf: '/tmp/test-krb5.conf'])
            ds.applyKrb5Conf()
            assertEquals '/tmp/test-krb5.conf', System.getProperty('java.security.krb5.conf')
        }
    }

    /**
     * Several Kerberos sources may name krb5.conf, as long as they agree.
     */
    void testKrb5ConfNamedTheSameByTwoSources() {
        keepingKrb5Conf {
            kerberosSource([principal: 'svc@CORP.EXAMPLE.COM', password: 'secret',
                            krb5Conf: '/tmp/test-krb5.conf'])
            ds.config.directoryservice.sources['kerberized2'] = [address: 'dc2', port: '389',
                kerberos: [principal: 'svc@OTHER.EXAMPLE.COM', password: 'secret',
                           krb5Conf: '/tmp/test-krb5.conf']]
            ds.applyKrb5Conf()
            assertEquals '/tmp/test-krb5.conf', System.getProperty('java.security.krb5.conf')
        }
    }

    /**
     * Kerberos sources naming different krb5.conf files fail, since Java uses
     * one per JVM.
     */
    void testKrb5ConfNamedDifferentlyFails() {
        keepingKrb5Conf {
            kerberosSource([principal: 'svc@CORP.EXAMPLE.COM', password: 'secret',
                            krb5Conf: '/tmp/one-krb5.conf'])
            ds.config.directoryservice.sources['kerberized2'] = [address: 'dc2', port: '389',
                kerberos: [principal: 'svc@OTHER.EXAMPLE.COM', password: 'secret',
                           krb5Conf: '/tmp/two-krb5.conf']]
            def e = shouldFail(IllegalStateException) { ds.applyKrb5Conf() }
            assertTrue e.message.contains('/tmp/one-krb5.conf')
            assertTrue e.message.contains('/tmp/two-krb5.conf')
        }
    }
}
