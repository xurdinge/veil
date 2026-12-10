"use strict";

const VeilSchedulingCommon=ChromeUtils.importESModule("resource://gre/modules/ExtensionCommon.sys.mjs").ExtensionCommon;
const VeilSchedulingConstants=ChromeUtils.importESModule("resource://gre/modules/AppConstants.sys.mjs").AppConstants;

// Gecko 163 fixes default incremental scheduling in HttpBaseChannel::Init
// (Mozilla d7052d22c49d). On older Gecko restrict the compatibility policy to
// ordinary web fetch/XHR with automatic priority. Never rewrite caller hints,
// critical CSS/scripts/fonts, browser/extension traffic, or HTTP headers.
this.veilNetworkScheduling=class extends VeilSchedulingCommon.ExtensionAPI {
  getAPI(context) {
    let observer;
    context.callOnClose({close(){
      if(observer)Services.obs.removeObserver(observer,"http-on-opening-request");
      observer=null;
    }});
    return {veilNetworkScheduling:{async install(){
      const version=Number.parseInt(VeilSchedulingConstants.MOZ_APP_VERSION,10);
      if(!Number.isFinite(version)||version>=163)return false;
      if(observer)return true;
      observer=subject=>{
        try{
          const channel=subject.QueryInterface(Ci.nsIHttpChannel);
          if(!channel.URI.schemeIs("http")&&!channel.URI.schemeIs("https"))return;
          const info=channel.loadInfo, principal=info.triggeringPrincipal;
          if(!principal||principal.isSystemPrincipal||!principal.schemeIs("http")&&!principal.schemeIs("https"))return;
          if(info.externalContentPolicyType!==Ci.nsIContentPolicy.TYPE_FETCH&&
             info.externalContentPolicyType!==Ci.nsIContentPolicy.TYPE_XMLHTTPREQUEST)return;
          const cos=channel.QueryInterface(Ci.nsIClassOfService);
          if(cos.incremental||cos.classFlags&(Ci.nsIClassOfService.Leader|Ci.nsIClassOfService.UrgentStart))return;
          if(cos.fetchPriority===Ci.nsIClassOfService.FETCHPRIORITY_HIGH||cos.fetchPriority===Ci.nsIClassOfService.FETCHPRIORITY_LOW)return;
          try{if(channel.getRequestHeader("Priority").trim())return;}catch(_){}
          cos.incremental=true;
        }catch(_){ /* Unsupported channels retain Gecko's native scheduling. */ }
      };
      Services.obs.addObserver(observer,"http-on-opening-request");
      return true;
    }}};
  }
};
