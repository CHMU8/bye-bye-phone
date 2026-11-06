import {createApp} from 'vue'
import Home from '../app/pages/home/index.uvue'
import {callNative} from './native-client'
import './style.css'
createApp(Home).mount('#app')
for(const [id,method] of [['exhaust','previewExhaustUsage'],['rest','previewAdvanceRest']])document.getElementById(id)?.addEventListener('click',()=>callNative(JSON.stringify({method,input:{}}),raw=>{document.getElementById('debug-result')!.textContent=JSON.parse(raw).code}))
