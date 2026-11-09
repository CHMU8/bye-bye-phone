import { cpSync,mkdirSync,readdirSync,copyFileSync,rmSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
const root=fileURLToPath(new URL('../',import.meta.url));
const target=`${root}app/uni_modules/device-guard/utssdk/app-android`;
mkdirSync(`${target}/generated`,{recursive:true});
function copySources(dir){ for(const file of readdirSync(dir,{withFileTypes:true})) {const path=`${dir}/${file.name}`;if(file.isDirectory())copySources(path);else if(file.name.endsWith('.kt'))copyFileSync(path,`${target}/generated/${file.name}`)} }
// Only generated output is replaced; native/android remains the canonical source.
rmSync(`${target}/generated`,{recursive:true,force:true});mkdirSync(`${target}/generated`);
copySources(`${root}native/android/core/src/main/kotlin`);copySources(`${root}native/android/guard/src/main/kotlin`);
cpSync(`${root}native/android/guard/src/main/res`,`${target}/res`,{recursive:true});
copyFileSync(`${root}native/android/guard/src/main/AndroidManifest.xml`,`${target}/AndroidManifest.xml`);
mkdirSync(`${target}/assets`,{recursive:true});
copyFileSync(`${root}docs/spec/schema-v1.sql`,`${target}/assets/schema-v1.sql`);
copyFileSync(`${root}docs/spec/migration-v2-durations.sql`,`${target}/assets/migration-v2-durations.sql`);
copyFileSync(`${root}content/development/bundle.json`,`${target}/assets/bundle.json`);
console.log('Synced canonical Kotlin sources, manifest and development assets for HBuilderX.');
