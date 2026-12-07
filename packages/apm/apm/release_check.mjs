import {readFileSync} from 'node:fs';
import {createHash} from 'node:crypto';
import {pathToFileURL} from 'node:url';
import {join} from 'node:path';
import {execFileSync} from 'node:child_process';
const [repo, deploymentPath, outcomePath] = process.argv.slice(2);
const read = p => JSON.parse(readFileSync(p, 'utf8').replace(/^\uFEFF/, ''));
const canonical = value => JSON.stringify(value, (_, item) => item && !Array.isArray(item) && typeof item === 'object'
  ? Object.fromEntries(Object.entries(item).sort(([a],[b]) => a.localeCompare(b))) : item);
export function assertDeploymentOutcome(deployment, outcome) {
  const nested = outcome.service;
  const outcomeVersion = outcome.version ?? nested?.version;
  const outcomeCommit = outcome.commit ?? nested?.releaseCommit;
  const expectedApp = process.env.APM_EXPECTED_APP;
  if (nested && (nested.version !== deployment.version || nested.releaseCommit !== deployment.commit))
    throw Error('Deployment/outcome service differs');
  if (outcome.outcome !== undefined && outcome.outcome !== 'deployed')
    throw Error('Deployment outcome is not deployed');
  if (deployment.kind !== 'deployment' || deployment.verdict !== 'pass' || !deployment.verifiedAt
    || (expectedApp && deployment.health?.app !== expectedApp)
    || !deployment.health?.app
    || deployment.health?.version !== deployment.version
    || deployment.health?.releaseCommit !== deployment.commit
    || outcomeVersion !== deployment.version || outcomeCommit !== deployment.commit)
    throw Error('Deployment/outcome readback differs');
}
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
try {
  if (outcomePath === 'source-adoption') {
    const adoption = read(deploymentPath);
    const {assertReviewRelease} = await import(pathToFileURL(join(repo, 'scripts/review.mjs')).href);
    const release = assertReviewRelease({repo, release: adoption.check?.release});
    const head = execFileSync('git',['-c','safe.directory=*','-C',repo,'rev-parse','HEAD'],{encoding:'utf8',windowsHide:true}).trim();
    if (adoption.kind !== 'source-only-adoption' || adoption.check?.verdict !== 'pass' || !adoption.at
      || adoption.commit !== head || adoption.commit !== adoption.check.commit || adoption.version !== release.version
      || adoption.check.releaseDigest !== release.releaseDigest || adoption.check.candidateDigest !== release.candidateDigest
      || adoption.check.reviewedCommit !== release.reviewedCommit) throw Error('Source adoption readback differs');
    console.log(JSON.stringify({kind:'source_adoption',version:adoption.version,commit:adoption.commit,
      verified_at:adoption.at,release_digest:release.releaseDigest}));
    process.exit(0);
  }
  const deployment = read(deploymentPath), outcome = read(outcomePath);
  const {digest, ...body} = deployment;
  if (createHash('sha256').update(canonical(body)).digest('hex') !== digest) throw Error('Deployment digest differs');
  const {assertReviewRelease} = await import(pathToFileURL(join(repo, 'scripts/review.mjs')).href);
  const release = assertReviewRelease({repo, release: deployment.release});
  for (const key of ['version', 'releaseDigest', 'candidateDigest', 'reviewedCommit'])
    if (release[key] !== deployment[key]) throw Error('Reviewed release differs: '+key);
  assertDeploymentOutcome(deployment, outcome);
  console.log(JSON.stringify({version: deployment.version, commit: deployment.commit,
    verified_at: deployment.verifiedAt, release_digest: deployment.releaseDigest}));
} catch (error) { console.error(error.message); process.exitCode = 2; }
}
