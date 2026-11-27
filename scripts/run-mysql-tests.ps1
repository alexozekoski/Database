# Runs the MySQL test suites in Docker: a MySQL container plus a JDK container that compiles the project and runs
# RunAllTest against it. Nothing needs to be installed besides Docker.
#
#   powershell -ExecutionPolicy Bypass -File scripts\run-mysql-tests.ps1
#   powershell -ExecutionPolicy Bypass -File scripts\run-mysql-tests.ps1 -Image mysql:8.0 -Keep
#
# -Image  MySQL image to test against (default mysql:8.4)
# -Keep   leave the MySQL container running afterwards (port 3306 is not published)
#
# Results: build\mysql-tests\runall-mysql.txt (summary) and runall-mysql-verbose.txt (every check).
param([string]$Image = "mysql:8.4", [switch]$Keep)

$ErrorActionPreference = "Continue"
$project = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$out = Join-Path $project "build\mysql-tests"
New-Item -ItemType Directory -Force $out | Out-Null
$network = "ujdbc-tests"
$mysql = "ujdbc-mysql"

docker network inspect $network *> $null
if ($LASTEXITCODE -ne 0) { docker network create $network | Out-Null }
docker rm -f $mysql *> $null

Write-Host "Starting $Image ..."
docker run -d --name $mysql --network $network -e MYSQL_ROOT_PASSWORD=root -e MYSQL_DATABASE=test $Image | Out-Null
if ($LASTEXITCODE -ne 0) { Write-Host "Could not start the MySQL container."; exit 1 }

$ready = $false
for ($i = 0; $i -lt 120; $i++) {
    docker exec $mysql mysql -h127.0.0.1 -uroot -proot -e "SELECT 1" *> $null
    if ($LASTEXITCODE -eq 0) { $ready = $true; break }
    Start-Sleep -Seconds 2
}
if (-not $ready) { Write-Host "MySQL did not become ready."; docker logs $mysql; exit 1 }

Write-Host "MySQL is ready. Compiling and running the tests ..."
docker run --rm --network $network -v "${project}:/project:ro" -v "${out}:/out" eclipse-temurin:21-jdk sh /project/scripts/run-tests-in-docker.sh
$code = $LASTEXITCODE

if (-not $Keep) {
    docker rm -f $mysql | Out-Null
    docker network rm $network | Out-Null
}
Write-Host "Summary: $out\runall-mysql.txt"
Write-Host "Details: $out\runall-mysql-verbose.txt"
exit $code
