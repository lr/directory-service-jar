# DirectoryService

DirectoryService is a Groovy-based library that allows you to interact with a v3-compliant LDAP server with minimal effort. It is built on top of the [Ping/UnboundID](http://www.pingidentity.com/) [LDAP SDK](https://github.com/pingidentity/ldapsdk) ([UnboundID LDAP SDK for Java](https://docs.ldap.com/ldap-sdk/docs/index.html)  [docs](https://docs.ldap.com/ldap-sdk/docs/javadoc/index.html)).

`DirectoryService` is made up of two key classes, the `DirectoryService` itself, and the `DirectoryServiceEntry` class, which is the class to which results are mapped.

## Install

Requires Java 21 or later. DirectoryService is built with Groovy 6 and the UnboundID LDAP SDK 7.

As of version `0.14.1`, you need to download and build the jar yourself. After cloning this repo, run the following (the Gradle wrapper downloads the right Gradle version for you):

    ./gradlew jar

The resulting jar file will be located in the `build/libs` directory.

In the `dependencies` section of a Gradle project's build.gradle, add the following:

```groovy
implementation 'org.apache.groovy:groovy:6.0.0'
implementation 'com.unboundid:unboundid-ldapsdk:7.0.6'
implementation files('<path to>/directory-service-jar-0.14.1.jar')
```

To run the tests:

    ./gradlew test

## Configure

DirectoryService requires two Maps to be configured:

* `directoryservice.sources`
* `directoryservice.dit`

Since both of these are Groovy Map objects, they must be put in a `.groovy` file (like `grails-app/conf/DSConfig.groovy` or some other ConfigSlurper file), and can not go in a `.properties` file. See [conf/Config.groovy](conf/Config.groovy) as an example.

### Directory Sources Map

The `directoryservice.sources` Map is called sources for a reason: You can have more than one directory source. I once worked where there was a main LDAP directory service, 5 AD domains, and an AD Global Catalog; that's 7 sources! So, this plugin is designed to work with all of your directory sources at once. This is very much modeled after that multiple `dataSource` feature of GORM.

The `directoryservice.sources` uses the following syntax:

```groovy
directoryservice.sources = [
    'source name':[
        address: String // Single address, multiple separated by a ",".
        port: String, // Single port, or multiple separated by a ",". Must match 'address' number.
        useSSL: boolean, // Optional, default false
        trustSSLCert: boolean, // Optional, default false
        followReferrals: boolean, // Optional, default true
        bindDN: String,
        bindPassword: String,
        kerberos: Map, // Optional: bind with Kerberos instead of bindDN (see below)
        useConnectionPool: boolean, // Optional
        initialConnections: integer, // Optional
        maxConnections: integer // Optional
    ],
]
```

So, if you have two sources, like an "enterprise directory", and "AD Global Catalog", your `directoryservice.sources` might look like this:

```groovy
directoryservice.sources = [
    'directory':[
        address: 'ldap.someu.edu',
        port: '636',
        useSSL: true,
        trustSSLCert: true
        bindDN: 'cn=some bind DN',
        bindPassword: 'MyPassw0rd!',
        useConnectionPool: true,
        initialConnections: 2,
        maxConnections: 5
    ],
    'adGC':[
        address: 'adgc.someu.edu',
        port: '3269',
        useSSL: true,
        trustSSLCert: true
        bindDN: 'cn=another bind DN',
        bindPassword: 'An0therPassw0rd!'
    ],
]
```

Since this is a `.groovy` file, you can replace any of the above values with references to your config system, or even `System.getenv(...)`

#### Kerberos

A source with a `kerberos` map binds with Kerberos (SASL GSSAPI) instead of a `bindDN`. By default the session is also encrypted by Kerberos (QoP `auth-conf`), so it is protected even on port 389 without SSL, and needs no certificates:

```groovy
directoryservice.sources = [
    'ad':[
        address: 'dc1.corp.example.com,dc2.corp.example.com',
        port: '389,389',
        useSSL: false,
        useConnectionPool: true,
        initialConnections: 2,
        maxConnections: 10,
        kerberos: [
            principal: 'svc-idms@CORP.EXAMPLE.COM',
            keytab: '/etc/idms/svc-idms.keytab',
            krb5Conf: '/etc/idms/krb5.conf'  // Optional; applies to the whole JVM
        ]
    ]
]
```

| Setting | Meaning |
|---|---|
| `principal` | Who to bind as, e.g. `svc-idms@CORP.EXAMPLE.COM`. Required. |
| `keytab` | Path to a keytab holding the principal's key. The usual choice for a service. |
| `password` | The principal's password, instead of a keytab. |
| `useTicketCache`, `ticketCache` | Use a ticket from `kinit` (optionally from the cache at `ticketCache`). Off unless set, so a server process never picks up whoever last ran `kinit`. |
| `qop` | The protection the session may use: a list, or a comma-separated string, of `auth-conf` (encrypted), `auth-int` (signed) and `auth` (authentication only). Default `auth-conf`. Without `auth-conf` and without SSL, a warning is logged, as the traffic is not encrypted. |
| `serverName` | The server to ask for a ticket for, when it is not the address connected to, e.g. through a tunnel or by IP address. The ticket is for `ldap/<serverName>`. |
| `servicePrincipalProtocol` | The service part of that principal. Default `ldap`. |
| `debug` | `true` prints the Kerberos exchange to standard out. |
| `krb5Conf` | Path to the krb5.conf to use (see below). |

The realm and the KDCs come from krb5.conf. Java reads it once for the whole JVM, from the `java.security.krb5.conf` system property (or its platform default), so `krb5Conf` sets that property when the DirectoryService is created. Several Kerberos sources may each set it, but they must name the same file, or the DirectoryService fails to start: one krb5.conf can describe several realms, and Java can only use one. Name the principal with its realm.

A pooled source binds each new connection with Kerberos, and rebinds the same way when a connection is reestablished. If a source has both `kerberos` and a `bindDN`, it uses Kerberos and logs a warning.

To reach a directory through a tunnel, such as SSM port forwarding to AWS Managed Microsoft AD, point `address` and `port` at the local end, set `serverName` to the domain controller's real name, and in krb5.conf set the realm's `kdc` to the forwarded KDC port and `udp_preference_limit = 1`, since tunnels forward TCP only.

You will see how these sources are referenced in the DIT Map, below.

### Directory DIT Map

The `directoryservice.dit` is another Map that is literally a map of your directory. Of course, you only need to map out the areas of your directory that you want to use. For instance, for the above two sources, we might have a few sections that we want to define: `people`, `departments`, `accounts`, and `groups` (at least one type of group).

The `directoryservice.dit` uses the following syntax:

```groovy
directoryservice.dit = [
    'base DN of the branch':[
        singular: String,
        plural: String,
        rdnAttribute: String,
        source: String,
        attributes: ['*'], // Optional, and default is *. See examples below.
        objectClass: ['top', 'person', 'inetOrgPerson', 'organizationalPerson'] // Optional
    ]
]
```

So, let's define our four branches and relate them to the two sources we defined in `directoryservice.sources`:

```groovy
directoryservice.dit = [
    'ou=people,dc=someu,dc=edu':[
        singular: 'person',
        plural: 'people',
        rdnAttribute: 'uid',
        source:'directory',
        attributes: ['*', 'isMemberOf'],
        objectClass: ['top', 'person', 'inetOrgPerson', 'organizationalPerson']
    ],
    'ou=departments,dc=someu,dc=edu':[
        singular: 'department',
        plural: 'departments',
        rdnAttribute: 'ou',
        source: 'directory',
        attributes: ['*', '+']
    ],
    'ou=groups,dc=someu,dc=edu':[
        singular: 'directoryGroup',
        plural: 'directoryGroups',
        rdnAttribute: 'cn',
        source: 'directory'
    ],
    'ou=accounts,dc=someu,dc=edu':[
        singular: 'account',
        plural: 'accounts',
        rdnAttribute: 'cn',
        source: 'adGC',
        attributes: ['sAMAccountName', 'employeeID', 'givenName', 'sn', 'memberOf']
    ],
    'ou=Groups,dc=someu,dc=edu':[
        singular: 'adGroup',
        plural: 'adGroups',
        rdnAttribute: 'cn',
        source: 'adGC'
    ]
]
```

As you can see above, we have two `ou=groups,dc=someu,dc=edu` branches, one in our enterprise directory, and one in AD. So, we get around this by making one of them -- in this case the AD groups OU -- have an uppercase "G". This works because Map keys are case-sensitive, but thankfully, directories usually do not care about case when specifying a base!

See the Usage section for details on how to perform searches using the information you configured above.

## Usage

### Add DirectoryService


```groovy
def directoryService
```

or

```groovy
DirectoryService directoryService
```

### Search (Find)

Unlike GORM, DirectoryService currently only supports `find<singular|plural>Where` methods, not the more sophisticated `<Object>.findBySomeattributeAndAnotherattribute` methods.

At this point you will see why we use a singular and plural name for each branch defined in `directoryService.dit`.

#### Find a Person

Using the example `dit` above, to find a person, you would do the following:

```groovy
def person = directoryService.findPersonWhere(uid:'12345')
def person = directoryService.findPersonWhere(sn:'rockwell', givenName:'lucas')
```

Since `uid` is the RDN attribute for the `ou=people` branch, the first search above is pretty much guaranteed to find just one person. Whereas the second could potentially fine more then one person. However, in both cases, DirectoryService will only return at most <strong>one</strong> record (which will be a DirectoryServiceEntry object). It only returns one because you are using the singular `findPersonWhere`, and semantically that means you only want one person.

This is similar to the GORM `get()` method.

#### Find People

To find more than one person, you would use the plural form that you defined in `dit`. For instance, for your people branch, you would use `findPeopleWhere`:

```groovy
def people = directoryService.findPeopleWhere(sn:'rockwell')
def people = directoryService.findPeopleWhere(departmentNumber:'12345')
```

Or multiple key/value pairs:

```groovy
def people = directoryService.findPeopleWhere(sn:'rockwell', st:'ca')
```

If you are searching for more than one of something, you can sort the result by providing an optional Map with a single key `sort` and the attribute by which you wish to sort:

```groovy
def people = directoryService.findPeopleWhere('sn':'rockwell', [sort:'cn'])
```

Or:

```groovy
def people = directoryService.findPeopleWhere(sn:'rockwell', st:'ca', [sort:'cn'])
```

Of course, the attribute you specify in the sort must be included in the return params in the dit entry (and the bind you are using must also have access to the attribute). Also, at this time, you can only specify one attribute on which to sort. If you want to be able to sort on more than one attribute, please let me know.

### Update (Save)

To be GORM-like, update is implemented as `save`, but unlike GORM, it is implemented on the DirectoryService object, and not the entry object itself. Below is an example of finding, updating, and then saving an entry:

```groovy
def person = directoryService.findPersonWhere('employeeNumber':'23576')
person.sn = 'Franklin-Jackson'
person.cn = ['Sally Franklin-Jackson', 'Franklin-Jackson, Sally']
person.displayName = 'Sally Franklin-Jackson'
person.mail = 'sally.franklin-jackson@somu.edu'
directoryService.save(person)
```

See the official docs and reference guide for more details about saving objects back to the directory.

`save()` returns `true` on success. If the server rejects the change, it returns `false` and puts the reason in `entry.errors['save']`. An object can be edited and saved as many times as needed.

### Update to Match Another Entry

When syncing, you usually have the entry as it should be (built from a source system) and the entry as it is in the directory. `modifyToMatch()` updates the directory entry so that the attributes you list match, exactly as if you had set each differing attribute by hand:

```groovy
def desired = new DirectoryServiceEntry([
    uid: '12345', sn: 'Franklin-Jackson', displayName: 'Sally Franklin-Jackson'
], 'person', directoryService)

def person = directoryService.findPersonWhere(uid: '12345')
person.modifyToMatch(desired, ['sn', 'displayName', 'initials'])
directoryService.save(person)
```

Attributes in the list that the desired entry lacks (`initials` above) are removed. Only listed attributes are compared, so operational attributes such as `entryUUID` are never touched. Any other unsaved changes on the entry are kept and saved with it.

### Change Records

Active Directory has no changelog. A source with `trackChanges: true` gets one: every successful `save()`, `delete()`, `rename()` and `move()` on it also writes a change record entry describing the change. This gives you a searchable history for troubleshooting, such as "why did this person lose access to these groups on 12/15?", without running a separate changelog process.

The source names the `dit` item where its records go (by its `singular` name), so the changelog is just another branch of your DIT. That `dit` item also says how records are named (`rdnAttribute`) and shaped (`objectClass`, `changeAttributes`):

```groovy
directoryservice.sources = [
    'ad':[
        // ...connection settings...
        trackChanges: true,
        changesDITItem: 'changeRecord'
    ]
]

directoryservice.dit = [
    'ou=changelog,dc=someu,dc=edu':[
        singular: 'changeRecord',
        plural: 'changeRecords',
        rdnAttribute: 'cn',
        source: 'directory',
        objectClass: ['top', 'ciChangeRecord'], // optional
        changeAttributes: [  // optional: the record's attribute names
            target: 'ciChangeTarget',     // required
            time: 'ciChangeTime',         // required
            type: 'ciChangeType',         // required
            changes: 'ciChanges',
            subject: 'ciChangeSubject',
            id: 'ciID',                   // copied from the changed entry
            modifier: 'ciModifiersName',
            reason: 'ciModifyReason'
        ],
        expireAfterDays: 90, // optional: Active Directory removes them itself (see below)
        subjectAttributes: ['member', 'uniqueMember'] // optional: values recorded as subjects
    ]
]
```

The values shown are the defaults (except `expireAfterDays`, which is not set), which match the `ciChangeRecord` class in the Canonical Identity schema (directory-service-tf). To use your own schema, set `objectClass` and only the `changeAttributes` names that differ. Set an optional name to `''` if your schema has no such attribute, and that part of the record is left out; without a `subject` attribute, `changesFor()` matches on the target DN instead. `id` names the identifier attribute on both the changed entry and the record; add `targetId` if the changed entry calls it something else.

Several sources can share one changes `dit` item, so one search finds changes made to any of them, for example both your directory and a corporate forest your sync writes to. Sources without `trackChanges` are not recorded. If `trackChanges` is set but `changesDITItem` is missing or unknown, a warning is logged and nothing is recorded. Changes to the change records themselves are never recorded.

Pass the reason for a change, and who or what made it, when saving:

```groovy
directoryService.save(group, [reason: 'No longer matches the dynamic rule for some group',
                              modifier: 'group-sync'])
```

To skip the change record for one change, whatever the config says, pass `skipChangeRecord: true`. This works with `save()`, `delete()`, `rename()` and `move()`, and is meant for cases such as loading entries whose history starts later. It only turns recording off: a source without `trackChanges` is never recorded.

```groovy
directoryService.save(person, [skipChangeRecord: true])
```

Each record is named `<rdnAttribute>=<time>-<uuid>` and holds the target DN, the time and type of change, the change itself as LDIF (binary), the target's id, the modifier (by default, the bind DN of the changed source) and reason, and every subject: the target's DN and `ciID`, plus each value added to or removed from a subject attribute such as a group's members. So one search finds every change that affected a person, including changes to the groups they were in:

```groovy
def since   = new java.text.SimpleDateFormat('yyyy-MM-dd').parse('2026-12-15')
def records = directoryService.changesFor('uid=12345,ou=people,dc=someu,dc=edu', since)
records.each { record ->
    println "${record.ciChangeTime} ${record.ciChangeType} ${record.ciChangeTarget}: ${record.ciModifyReason}"
    println new String(record.entry.getAttributeValueBytes('ciChanges'), 'UTF-8')
}
```

`changesFor()` searches every changes branch in use. Since the changes branch is a `dit` item, its finders work too, e.g. `directoryService.findChangeRecordsWhere(ciChangeTarget: dn)`.

Recording is best-effort: if a record cannot be written, the failure is logged and the save still succeeds.

Change records are kept until you delete them; this library never does. For most directories, delete old ones with a scheduled job that searches on the time attribute.

In Active Directory, deleting is not enough. A deleted record stays as a deleted object and then a tombstone, by default for about another year, and where the number of objects is limited, such as AWS Managed Microsoft AD, it still counts. Set `expireAfterDays` (1 to 365) instead, and each record is created as a [dynamic object](https://learn.microsoft.com/en-us/windows/win32/ad/dynamic-objects), which AD removes by itself without a tombstone:

- There is no way to get an expired record back.
- A record keeps the lifetime it was created with. Changing the setting only affects new ones, and records from before you set it do not expire.
- Leave it unset for other directories. They refuse such records, which is logged, and the change itself still succeeds.

### Add (Create)

Build a new entry with one of the `DirectoryServiceEntry` constructors meant for creating entries, then `save()` it. A new entry (`entry.isNew()`) is added to the directory with all of its attributes; after that, it is an ordinary entry, and the next `save()` is a modify.

```groovy
def person = new DirectoryServiceEntry([
    uid: '12345', sn: 'Nguyen', givenName: 'Ana', cn: ['Nguyen, Ana', 'Ana Nguyen']
], 'person', directoryService)
person.mail = 'ana.nguyen@someu.edu'   // edits before the first save are part of the add
directoryService.save(person, [reason: 'New hire', modifier: 'hr-sync'])
```

The constructor builds the DN from the `dit` item's `rdnAttribute` and base DN, and takes `objectClass` from the attributes you pass or, failing that, from the `dit` item. If the server rejects the add (the entry already exists, say), `save()` returns `false`, puts the reason in `entry.errors['save']`, and the entry stays new.

### Delete

```groovy
def person = directoryService.findPersonWhere(uid: '12345')
directoryService.delete(person, [reason: 'Duplicate record'])
```

`delete()` returns `true` on success, or `false` with the reason in `entry.errors['delete']`. Deleting a group records a change for each of its members, so a person who lost access when a group was deleted can find out why.

The directory refuses to delete an entry that has entries below it. To delete them all, pass `true` as the third argument, `deleteTree`, which defaults to `false`:

```groovy
directoryService.delete(orgUnit, [:], true)
```

This sends the tree delete control (`1.2.840.113556.1.4.805`), which the directory has to support and the bind user has to be allowed to use. **A tree delete writes no change records,** not even for the entry you passed in, and it doesn't use `changeInfo`. If you need the records, delete the entries one at a time, from the bottom up.

Afterwards the object keeps its attributes and is new again, so `save()` adds it back (only the object itself: after a tree delete, what was below it is gone). This needs only the attributes a client may write: an entry read with operational attributes (`'+'`) may be refused unless you remove them first.

### Rename and Move

```groovy
def person = directoryService.findPersonWhere(uid: '12345')
directoryService.rename(person, 'uid=12346', [reason: 'ID correction'])
directoryService.move(person, 'ou=former,dc=someu,dc=edu', [reason: 'Terminated'])
```

`rename()` gives the entry a new RDN under the same parent; as with any LDAP rename, the old RDN value is removed from the entry and the new one added. `move()` keeps the RDN and changes the parent, which must be a `dit` base DN, or below one, in the same source as the entry: an entry cannot be moved from one directory server to another. The object is updated to match, including its base DN after a move, so it can be edited and saved again straight away.

Both refuse an entry with unsaved changes (save or discard them first), and return `false` with the reason in `entry.errors['rename']` or `entry.errors['move']`. The change record's target is the old DN, and its subjects include the new DN, so the entry's history can be followed across the change.

## License

DirectoryService is licensed under the terms of the [BSD 3-Clause License](LICENSE). The UnboundID LDAP SDK is licensed under the terms of three different licenses. Please see the [UnboundID LDAP SDK for Java docs page](https://www.unboundid.com/products/ldap-sdk/docs/javadoc/index.html) for more information.