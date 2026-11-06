import { readFileSync,writeFileSync } from 'node:fs'
import { createHash,sign,verify } from 'node:crypto'
import { validateBundle } from './validate.mjs'
export function envelopeFor(bytes,privateKey,keyId){const bundle=JSON.parse(bytes.toString('utf8'));const errors=validateBundle(bundle,{release:true});if(errors.length)throw Error(errors.slice(0,5).join('; '));return {schemaVersion:1,bundleId:bundle.id,keyId,sha256:createHash('sha256').update(bytes).digest('hex'),signature:sign(null,bytes,privateKey).toString('base64')}}
export function verifyEnvelope(bytes,manifest,publicKey){return manifest.schemaVersion===1&&manifest.sha256===createHash('sha256').update(bytes).digest('hex')&&verify(null,bytes,publicKey,Buffer.from(manifest.signature,'base64'))}
// Signing is explicit, offline, and never embeds private key material in output.
if(process.argv[2]==='sign'){
 const [, , ,bundlePath,keyPath,keyId,outputPath]=process.argv
 if(!bundlePath||!keyPath||!keyId||!outputPath)throw Error('Usage: node package.mjs sign bundle.json private-key.pem key-id manifest-output.json')
 writeFileSync(outputPath,JSON.stringify(envelopeFor(readFileSync(bundlePath),readFileSync(keyPath),keyId),null,2)+'\n',{flag:'wx'})
}
