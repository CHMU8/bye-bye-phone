import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath } from 'node:url'
const root=fileURLToPath(new URL('../',import.meta.url))
export default defineConfig({
 root:root+'preview',
 publicDir:root+'app/static',
 plugins:[{name:'shared-uvue-preview',enforce:'pre',transform(code,id){
  if(id.endsWith('.uvue'))return code.replace(/lang="uts"/g,'lang="ts"')
   .replace(/<image\b/g,'<img').replace(/<\/image>/g,'').replace(/\/static\/icons\//g,'/icons/')
   .replace(/password="true"\s+type="number"/g,'type="password" inputmode="numeric"')
   .replace(/:type="([^"]+)"/g,(_,expression)=>`type="text" :inputmode="${expression.replace(/'number'/g,"'numeric'")}"`)
 }},vue({include:[/\.vue$/,/\.uvue$/],template:{compilerOptions:{isCustomElement:tag=>['view','text','scroll-view'].includes(tag)}}})],
 resolve:{alias:{'@/uni_modules/device-guard':root+'preview/native-client.ts'}},
 server:{host:'127.0.0.1',port:4173,strictPort:true,fs:{allow:[root]},proxy:{'/rpc':{target:'http://127.0.0.1:4318',changeOrigin:true}}},
 build:{outDir:'dist'},define:{__PREVIEW__:true}
})
