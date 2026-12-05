def dir = new File(basedir, 'target/xspec-reports/junit')
assert dir.list() as Set == ['TEST-two.hello.xml', 'TEST-query.xml'] as Set : "got ${dir.list()}"
// XQuery tests are reported as skipped, not run
def q = new groovy.xml.XmlSlurper().parse(new File(dir, 'TEST-query.xml'))
assert q.@skipped == '1'
assert q.testsuite.testcase.skipped.@message.toString().contains('XQuery')
def log = new File(basedir, 'build.log').text
assert log.contains('Skipped query.xspec: XQuery XSpec tests are not supported')
return true
