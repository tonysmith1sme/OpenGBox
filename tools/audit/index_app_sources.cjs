// Run in the repository root. The outputs contain paths, hashes and line numbers only.
// A package constant/reference is an inspection lead, not proof of a runtime policy.
const fs = require('node:fs')
const crypto = require('node:crypto')
const assert = require('node:assert/strict')
const digest = v => crypto.createHash('sha256').update(v).digest('hex')
const root = 'docs/gbox-audit/'
const scopes = [
    ['app', '.analysis/jadx/sources/', 'com/gbox/'],
    ['helper', '.analysis/jadx-helper/sources/', 'com/gbox/'],
    ['helper', '.analysis/jadx-helper/sources/', 'com/vmos/'],
    ['sdk', '.analysis/jadx/sources/', 'com/vlite/sdk/'],
]
const apk = 'GBox_1.8.4.02.apk'
assert.equal(digest(fs.readFileSync(apk)), 'e19f71b249ae190067c52de84c586696315b8e305192c56710961fa72334f5ad')
const helper = '.analysis/apktool/assets/preset_apps/gbox-helper.apk'
assert.equal(digest(fs.readFileSync(helper)), require('../../docs/gbox-audit/binary-inventory.json').find(x=>x.source===helper).sha256)
const constants = 'com/gbox/android/utils/t1.java'
const names = new Map([...fs.readFileSync(scopes[0][1]+constants, 'utf8').matchAll(
    /String ((?:\w+_PACKAGE_NAME)|GBOX_HELPER) = "([A-Za-z0-9._]+)";/g)].map(m => [m[1], m[2]]))
const targets = new Set([...names.values(),
    'com.google.android.apps.maps', 'com.google.android.apps.photos',
    'com.google.android.apps.docs', 'com.google.android.play.games', 'com.google.android.apps.youtube.music',
    'com.google.android.apps.translate', 'com.google.android.apps.messaging', 'com.google.android.calendar',
    'com.google.android.webview', 'com.android.webview', 'com.google.android.gsf.login',
    'com.instagram.android','org.telegram.messenger','org.telegram.messenger.web',
    'jp.naver.line.android','com.twitter.android','com.facebook.orca','com.xingin.xhs',
    'com.tencent.mm','com.zhiliaoapp.musically','com.spotify.music','kajfosz.antimatterdimensions'])
const interceptor = 'com/gbox/android/components/f.java'
const interceptText = fs.readFileSync(scopes[0][1]+interceptor,'utf8')
function resolveConstant(key) {
    if (/^"[\w.]+"/.test(key)) return JSON.parse(key)
    assert.ok(/^com\.(?:gbox|vlite\.sdk)\.[\w.]+$/.test(key),key)
    const parts = key.split('.')
    const field = parts.pop()
    const source = fs.readFileSync(scopes[0][1]+parts.join('/')+'.java','utf8')
    const value = source.match(new RegExp('String '+field+' = "([\\w.]+)";'))?.[1]
    assert.ok(value,key)
    return value
}
const policies = ['package\tthreshold\tinstallType\tsource\tline']
for (const [i,line] of interceptText.split('\n').entries()) {
    if (!line.includes('MapsKt.mapOf(')) continue
    for (const m of line.matchAll(/new com\.gbox\.android\.model\.GpUpdateInfo\(([\w."]+), (\d+)L?, (\d+)\)/g)) {
        const pkg = resolveConstant(m[1])
        targets.add(pkg)
        policies.push([pkg,m[2],m[3],interceptor,i+1].join('\t'))
    }
}
assert.equal(policies.length-1,47,'unexpected default update table')
assert.equal(new Set(policies.slice(1).map(row=>row.split('\t')[0])).size,47)
const inventory = ['scope\tsource\tsha256\tbytes\tdecompileGaps']
const references = ['package\tscope\tsource\tline\tkind']
const summary = {}
function output(file, rows) {
    const body = rows.join('\n')+'\n'
    if (process.argv.includes('--check')) assert.ok(fs.readFileSync(root+file,'utf8').replaceAll('\r\n','\n') === body, file+' is stale')
    else fs.writeFileSync(root+file,body)
}
for (const [scope, folder, prefix] of scopes) {
    const files = fs.readdirSync(folder + prefix, { recursive: true })
        .filter(n=>n.endsWith('.java')).map(n=>prefix+n.replaceAll('\\','/')).sort()
    assert.ok(files.length, prefix)
    const stats = summary[scope] ??= { files: 0, gaps: 0, affected: 0 }
    for (const source of files) {
        const bytes = fs.readFileSync(folder+source)
        const code = bytes.toString()
        const gaps = (code.match(/Method not decompiled: /g) ?? []).length
        stats.files++
        stats.gaps += gaps
        if (gaps) stats.affected++
        if (scope !== 'sdk') inventory.push([scope,source,digest(bytes),bytes.length,gaps].join('\t'))
        for (const [i,line] of code.split('\n').entries()) {
            const trimmed = line.trimStart()
            if (/^(?:@kotlin\.Metadata|\/\/|\/\*|\*)/.test(trimmed)) continue
            const seen = new Set()
            const note = (pkg, kind) => {
                if (pkg && targets.has(pkg)) seen.add([pkg,scope,source,i+1,kind].join('\t'))
            }
            for (const match of line.matchAll(/"([a-zA-Z0-9_]+(?:\.[a-zA-Z0-9_]+){1,15})"/g)) {
                const value = match[1]
                if (targets.has(value)) note(value,source === constants ? 'declaration' : 'literal')
                else {
                    // A package-prefixed class, permission or action can be a
                    // useful lead even when the package itself is obfuscated.
                    const parts = value.split('.')
                    while (parts.length > 2) {
                        parts.pop()
                        const prefix = parts.join('.')
                        if (targets.has(prefix)) { note(prefix,'qualified'); break }
                    }
                }
            }
            for (const match of line.matchAll(/\bcom\.gbox\.android\.utils\.t1\.([\w]+)/g))
                note(names.get(match[1]), 'symbol')
            references.push(...seen)
        }
    }
}
references.splice(1, references.length-1, ...references.slice(1).sort())
output('app-source-index.tsv',inventory)
output('install-rule-index.tsv',policies)
output('package-references.tsv',references)
const found = new Set(references.slice(1).map(r=>r.split('\t')[0]))
output('package-scan.tsv',['package\tmatched', ...[...targets].sort().map(pkg=>pkg+'\t'+found.has(pkg))])
console.log(summary, 'targets',targets.size,'matched',found.size, 'references',references.length-1)
