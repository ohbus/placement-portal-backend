#!/usr/bin/env bash
set -euo pipefail

repo_root="$(cd "$(dirname "$0")/.." && pwd)"
evidence_dir="$repo_root/build/package-evidence"
mkdir -p "$evidence_dir"
rm -f "$evidence_dir/checksums.sha256" "$evidence_dir/bom.json"

"$repo_root/gradlew" assemble --no-daemon
artifacts=()
while IFS= read -r artifact; do
  artifacts+=("$artifact")
done < <(find "$repo_root/services" -path '*-service/build/libs/*.jar' -type f ! -name '*-plain.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' | sort)
[[ "${#artifacts[@]}" -gt 0 ]] || { echo "no packaged service jars found" >&2; exit 1; }
for artifact in "${artifacts[@]}"; do
  sha256sum "$artifact" >>"$evidence_dir/checksums.sha256"
done

init_script="$(mktemp)"
trap 'rm -f "$init_script"' EXIT
cat >"$init_script" <<'GRADLE'
gradle.projectsEvaluated {
    rootProject.subprojects.findAll { it.name.endsWith('-service') }.each { service ->
        service.tasks.register('runtimeArtifactEvidence') {
            doLast {
                def components = service.configurations.getByName('runtimeClasspath').resolvedConfiguration.resolvedArtifacts.collect { artifact ->
                    def id = artifact.moduleVersion.id
                    [type: 'library', group: id.group, name: id.name,
                        version: id.version, purl: "pkg:maven/${id.group}/${id.name}@${id.version}",
                        hashes: [[alg: 'SHA-256', content: java.security.MessageDigest.getInstance('SHA-256').digest(artifact.file.bytes).encodeHex().toString()]]]
                }
                new File(service.layout.buildDirectory.get().asFile, 'runtime-artifacts.json').text =
                    groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(components)) + '\n'
            }
        }
    }
}
GRADLE
"$repo_root/gradlew" -I "$init_script" runtimeArtifactEvidence --no-daemon

node - "$evidence_dir/bom.json" "$repo_root/services" "${artifacts[@]}" <<'NODE'
const fs = require('fs');
const path = require('path');
const output = process.argv[2];
const dependencies = [...new Map(fs.readdirSync(process.argv[3]).filter(name => name.endsWith('-service')).flatMap(name => JSON.parse(fs.readFileSync(path.join(process.argv[3], name, 'build/runtime-artifacts.json'), 'utf8'))).map(component => [component.purl, component])).values()];
if (!dependencies.length || dependencies.some((component) => !component.hashes?.[0]?.content)) throw new Error('resolved dependency evidence is missing');
const artifacts = process.argv.slice(4);
const components = artifacts.map((artifact) => ({
  type: 'application',
  name: path.basename(artifact),
  version: '0.1.0-SNAPSHOT',
  hashes: [{ alg: 'SHA-256', content: require('crypto').createHash('sha256').update(fs.readFileSync(artifact)).digest('hex') }],
}));
components.push(...dependencies);
fs.writeFileSync(output, JSON.stringify({ bomFormat: 'CycloneDX', specVersion: '1.5', version: 1, components }, null, 2) + '\n');
NODE
echo "packaging evidence written to $evidence_dir"
