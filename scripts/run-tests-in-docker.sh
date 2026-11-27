#!/bin/sh
# Called by run-mysql-tests.ps1 inside a JDK container: compiles the project mounted read-only at /project and runs
# the MySQL suites of RunAllTest against the ujdbc-mysql container. Results go to /out.
cd /project || exit 2
CP="$(ls lib/*.jar | tr '\n' ':')"
mkdir -p /work/classes /work/test-classes
echo "Compiling ..."
javac -nowarn -encoding UTF-8 --release 17 -cp "$CP" -d /work/classes $(find src -name '*.java') || exit 2
javac -nowarn -encoding UTF-8 --release 17 -cp "$CP:/work/classes" -d /work/test-classes $(find test -name '*.java') || exit 2

PROPS="-Dtests.mysql=true -Dtests.mysql.host=ujdbc-mysql -Dtests.mysql.password=root -Dtests.mysql.database=test"
RUN="java $PROPS -cp /work/classes:/work/test-classes:$CP github.alexozk.database.RunAllTest"

$RUN mysql > /out/runall-mysql.txt 2>&1
code=$?
cat /out/runall-mysql.txt
$RUN -v mysql > /out/runall-mysql-verbose.txt 2>&1
exit $code
