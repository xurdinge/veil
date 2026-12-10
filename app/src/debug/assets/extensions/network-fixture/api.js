"use strict";
const NetworkFixtureCommon=ChromeUtils.importESModule("resource://gre/modules/ExtensionCommon.sys.mjs").ExtensionCommon;
this.veilNetworkFixture=class extends NetworkFixtureCommon.ExtensionAPI {
  getAPI(context) {
    const dns=Cc["@mozilla.org/network/native-dns-override;1"].getService(Ci.nsINativeDNSResolverOverride);
    const db=Cc["@mozilla.org/security/x509certdb;1"].getService(Ci.nsIX509CertDB);
    const hosts=new Set(),certs=[];
    let schedulingObserver,traceObserver,activityObserver;
    const requests=new Map(),traceStarted=Date.now();
    const traceTopics=["http-on-opening-request","http-on-examine-response","http-on-stop-request","http-on-failed-opening-request"];
    const clear=()=>{
      if(traceObserver){for(const topic of traceTopics)Services.obs.removeObserver(traceObserver,topic);traceObserver=null;}
      if(activityObserver){Cc["@mozilla.org/network/http-activity-distributor;1"].getService(Ci.nsIHttpActivityDistributor).removeObserver(activityObserver);activityObserver=null;}
      requests.clear();
      if(schedulingObserver){Services.obs.removeObserver(schedulingObserver,"http-on-opening-request");schedulingObserver=null;}
      for(const host of hosts)dns.clearHostOverride(host);hosts.clear();Services.dns.clearCache(false);
      for(const cert of certs)db.deleteCertificate(cert);certs.length=0;
    };
    context.callOnClose({close:clear});
    return {veilNetworkFixture:{async configure(config){
      if(config.clear)clear();
      if(config.trace&&!traceObserver){
        // Endpoints are only populated by Necko while an activity observer is active.
        // Do not retain headers, cookie values, URL queries, or response bodies.
        activityObserver={observeActivity(channel,type,subtype,timestamp,size){
          try{
            const row=requests.get(String(channel.QueryInterface(Ci.nsIHttpChannel).channelId));if(!row)return;
            // PR_Now is epoch microseconds. Keep the event's socket-thread time
            // separate from delivery time on the main thread; callback queuing
            // must not be mistaken for a slow network response.
            const at=timestamp/1000-traceStarted,deliveredAt=Date.now()-traceStarted;
            row.activityDeliveryDelayMs=Math.max(row.activityDeliveryDelayMs||0,deliveredAt-at);
            if(subtype===Ci.nsIHttpActivityObserver.ACTIVITY_SUBTYPE_RESPONSE_START)row.networkFirstAt=at;
            if(subtype===Ci.nsIHttpActivityObserver.ACTIVITY_SUBTYPE_RESPONSE_COMPLETE){row.networkCompleteAt=at;row.networkBytes=size;}
            if(subtype===Ci.nsISocketTransport.STATUS_RECEIVING_FROM){row.networkLastDataAt=at;row.networkBytes=size;}
          }catch(_){}
        },get isActive(){return true;},QueryInterface:ChromeUtils.generateQI(["nsIHttpActivityObserver"])};
        Cc["@mozilla.org/network/http-activity-distributor;1"].getService(Ci.nsIHttpActivityDistributor).addObserver(activityObserver);
        traceObserver=(subject,topic)=>{
          try{
            const ch=subject.QueryInterface(Ci.nsIHttpChannel),p=ch.loadInfo.triggeringPrincipal;
            if(ch.loadInfo.externalContentPolicyType!==Ci.nsIContentPolicy.TYPE_DOCUMENT&&(!p||p.isSystemPrincipal||!p.schemeIs("http")&&!p.schemeIs("https")))return;
            if(!ch.URI.schemeIs("http")&&!ch.URI.schemeIs("https"))return;
            const id=String(ch.channelId),at=Date.now()-traceStarted;
            let row=requests.get(id);
            if(!row){if(requests.size>=2000)return;row={id,host:ch.URI.host,path:ch.URI.filePath,type:ch.loadInfo.externalContentPolicyType,start:at};requests.set(id,row);}
            if(topic==="http-on-examine-response")row.headersAt=at;
            if(topic==="http-on-stop-request"||topic==="http-on-failed-opening-request"){row.stop=at;row.status=ch.status;}
            try{row.remote=ch.QueryInterface(Ci.nsIHttpChannelInternal).remoteAddress;}catch(_){}
            try{row.priority=ch.getRequestHeader("Priority");}catch(_){}
          }catch(_){}
        };
        for(const topic of traceTopics)Services.obs.addObserver(traceObserver,topic);
      }
      if(typeof config.incremental==="boolean"&&!schedulingObserver){
        schedulingObserver=subject=>{
          try{
            const channel=subject.QueryInterface(Ci.nsIHttpChannel),info=channel.loadInfo,p=info.triggeringPrincipal;
            if(!p||p.isSystemPrincipal||!p.schemeIs("http")&&!p.schemeIs("https"))return;
            if(info.externalContentPolicyType!==Ci.nsIContentPolicy.TYPE_FETCH&&info.externalContentPolicyType!==Ci.nsIContentPolicy.TYPE_XMLHTTPREQUEST)return;
            const cos=channel.QueryInterface(Ci.nsIClassOfService);
            if(cos.classFlags&(Ci.nsIClassOfService.Leader|Ci.nsIClassOfService.UrgentStart))return;
            if(cos.fetchPriority===Ci.nsIClassOfService.FETCHPRIORITY_HIGH||cos.fetchPriority===Ci.nsIClassOfService.FETCHPRIORITY_LOW)return;
            try{if(channel.getRequestHeader("Priority").trim())return;}catch(_){}
            cos.incremental=config.incremental;
          }catch(_){}
        };
        Services.obs.addObserver(schedulingObserver,"http-on-opening-request");
      }
      if(config.ca)certs.push(db.addCertFromBase64(config.ca,"C,,"));
      if(config.host){
        if(!config.host.endsWith(".network-fixture.test"))throw new Error("Only fixture domains are permitted");
        dns.clearHostOverride(config.host);hosts.add(config.host);
        for(const ip of config.addresses || []){
          if(ip!=="::1"&&!/^127\.0\.0\.[1-8]$/.test(ip))throw new Error("Only loopback is permitted");
          dns.addIPOverride(config.host,ip);
        }
        if(config.https){
          const packet=config.https;
          dns.addHTTPSRecordOverride(config.host,packet,packet.length);
        }
        Services.dns.clearCache(false);
      }
      return {ok:true,...(config.report?{requests:[...requests.values()]}:{})};
    }}};
  }
};
