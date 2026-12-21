$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $projectRoot
$env:ANNOTATION_ENABLED = 'true'
Write-Host 'Floorplan annotator: http://localhost:8082/annotate.html' -ForegroundColor Green
mvn spring-boot:run '-Dspring-boot.run.arguments=--server.port=8082'
