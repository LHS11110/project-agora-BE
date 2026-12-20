#include "service/CanvasBrokerOperations.hpp"
#include "TestSupport.hpp"
using Json=nlohmann::json;
void operations(){
 const Json shape{{"kind","shape"},{"shapeType","rectangle"},{"x",0},{"y",0},{"width",1},{"height",1},{"permission","writers"}};
 std::map<std::string,Json> store{{"box",shape}};
 auto read=[&](const std::string& id)->std::optional<Json>{return store.count(id)?std::optional<Json>(store[id]):std::nullopt;};
 auto run=[&](Json ops){return agora::broker::prepare(ops,read,{"writers"},false);};
 auto reject=[&](Json ops){bool rejected=false;try{run(ops);}catch(const std::invalid_argument&){rejected=true;}AGORA_CHECK(rejected);};
 const std::unordered_set<std::string> all_roles{"writers","readers","disabled"},read_roles{"writers","readers"},write_roles{"writers"};
 const std::unordered_set<std::string> disjoint{"other"};
 for(const auto& op:Json::array({{{"action","create"},{"id","new"},{"patch",shape}},{{"action","delete"},{"id","box"}}})){
  bool denied=false;
  try{agora::broker::prepare(Json::array({op}),read,write_roles,false,&read_roles,nullptr,&all_roles,&disjoint,&disjoint);}
  catch(const std::invalid_argument&){denied=true;}
  AGORA_CHECK(denied);
 }
 auto multi=shape;multi["permission"]=Json::array({"writers","readers","disabled"});
 auto shared=agora::broker::prepare(Json::array({{{"action","create"},{"id","shared"},{"patch",multi}}}),read,write_roles,false,&read_roles,nullptr,&all_roles);
 AGORA_CHECK(queryCanAccess(shared.items["shared"],{"readers"},false)&&!queryCanAccess(shared.items["shared"],{"disjoint"},false));
 auto automatic=shape;automatic.erase("permission");auto inferred=agora::broker::prepare(Json::array({{{"action","create"},{"id","automatic"},{"patch",automatic}}}),read,write_roles,false,&read_roles,nullptr,&all_roles);
 AGORA_CHECK(queryPermissionGroups(inferred.items["automatic"])==all_roles);
 bool forged=false;multi["permission"].push_back("outsider");try{agora::broker::prepare(Json::array({{{"action","create"},{"id","forged"},{"patch",multi}}}),read,write_roles,false,&read_roles,nullptr,&all_roles);}catch(const std::invalid_argument& e){forged=std::string(e.what())=="ITEM_PERMISSION_DENIED";}AGORA_CHECK(forged);
 auto created=run(Json::array({{{"action","create"},{"id","new"},{"patch",shape}}}));
 AGORA_CHECK(created.items["new"]==shape&&created.expected["new"]==-1);
 auto note=Json{{"kind","note"},{"text","Meeting notes"},{"x",.15},{"y",.15},{"width",.18},{"height",.14}};
 auto create_note=Json::array({{{"action","create"},{"id","legacy-note"},{"patch",note}}});
 auto legacy_note=agora::broker::prepare(create_note,read,write_roles,false,&read_roles,nullptr,&all_roles);
 store["legacy-note"]=legacy_note.items["legacy-note"];
 store["legacy-note"]["aiGenerated"]=true;
 auto edited_note=run(Json::array({{{"action","patch"},{"id","legacy-note"},{"patch",{{"text","Updated"}}}}}));
 AGORA_CHECK(!edited_note.items["legacy-note"].contains("aiGenerated"));
 create_note[0]["patch"]["aiGenerated"]=true;
 reject(create_note);
 reject(Json::array({{{"action","patch"},{"id","legacy-note"},{"patch",{{"aiGenerated",true}}}}}));
 store["legacy-note"]["__broker_revision"]=7;
 const auto delete_note=Json::array({{{"action","delete"},{"id","legacy-note"},{"expected_revision",7}}});
 const auto removed_note=run(delete_note);
 AGORA_CHECK(removed_note.items.size()==1&&removed_note.items["legacy-note"].is_null()&&!removed_note.items.contains("box"));
 store["legacy-note"]["__broker_revision"]=8;
 reject(delete_note);
 store["legacy-note"]["__broker_revision"]=7;
 store["legacy-note"]["locked"]=true;
 reject(delete_note);
 store["box"]["__broker_revision"]=4;
 auto versioned=run(Json::array({{{"action","patch"},{"id","box"},{"expected_revision",4},{"patch",{{"color","blue"}}}}}));
 AGORA_CHECK(versioned.items["box"]["color"]=="blue");
 reject(Json::array({{{"action","patch"},{"id","box"},{"expected_revision",3},{"patch",{{"color","blue"}}}}}));
 reject(Json::array({{{"action","delete"},{"id","box"},{"expected_revision",3}}}));
 store["box"].erase("__broker_revision");
 store["source-code"]={{"kind","text"},{"renderMode","code"},{"text","old"},{"permission","writers"},{"__broker_revision",4},{"automerge_snapshot","AA=="},{"automerge_changes",Json::array()}};
 auto source_edit=run(Json::array({{{"action","patch"},{"id","source-code"},{"expected_revision",4},{"patch",{{"text","new"}}},{"unset",Json::array({"automerge_snapshot","automerge_changes"})}}}));
 AGORA_CHECK(source_edit.items["source-code"]["text"]=="new"&&!source_edit.items["source-code"].contains("automerge_snapshot"));
 store.erase("source-code");
 auto lock=run(Json::array({{{"action","patch"},{"id","box"},{"patch",{{"locked",true}}}}}));
 AGORA_CHECK(lock.items["box"]["locked"]==true);
 store["box"]=lock.items["box"];
 reject(Json::array({{{"action","translate"},{"ids",Json::array({"box"})},{"dx",1},{"dy",0}}}));
 reject(Json::array({{{"action","delete"},{"id","box"}}}));
 reject(Json::array({{{"action","patch"},{"id","box"},{"patch",{{"color","blue"}}}}}));
 reject(Json::array({{{"action","patch"},{"id","box"},{"patch",{{"locked",false},{"x",2}}}}}));
 reject(Json::array({{{"action","patch"},{"id","box"},{"patch",Json::object()},{"unset",Json::array({"locked"})}}}));
 auto unlock=run(Json::array({{{"action","patch"},{"id","box"},{"patch",{{"locked",false}}}}}));AGORA_CHECK(unlock.items["box"]["locked"]==false);
 bool admin_denied=false;try{agora::broker::prepare(Json::array({{{"action","delete"},{"id","box"}}}),read,{},true);}catch(const std::invalid_argument& e){admin_denied=std::string(e.what())=="ITEM_LOCKED";}AGORA_CHECK(admin_denied);
 store["box"]=shape;
 // Channels: text/voice channels and categories are accepted; their fields stay on channel items.
 const Json text_channel{{"kind","channel"},{"channelType","text"},{"name","general-2"},{"order",1},{"x",0},{"y",0},{"width",0.01},{"height",0.01},{"permission","writers"}};
 auto category=text_channel;category["channelType"]="category";category["name"]="Team";
 auto voice_channel=text_channel;voice_channel["channelType"]="voice";voice_channel["categoryId"]="cat";
 auto channels=run(Json::array({{{"action","create"},{"id","chan"},{"patch",text_channel}},{{"action","create"},{"id","cat"},{"patch",category}},{{"action","create"},{"id","call"},{"patch",voice_channel}}}));
 AGORA_CHECK(channels.items["chan"]["channelType"]=="text"&&channels.items["call"]["categoryId"]=="cat"&&channels.items["cat"]["name"]=="Team");
 auto bad_type=text_channel;bad_type["channelType"]="video";reject(Json::array({{{"action","create"},{"id","bad-type"},{"patch",bad_type}}}));
 auto no_name=text_channel;no_name.erase("name");reject(Json::array({{{"action","create"},{"id","no-name"},{"patch",no_name}}}));
 auto nested=category;nested["categoryId"]="cat";reject(Json::array({{{"action","create"},{"id","nested"},{"patch",nested}}}));
 auto shape_named=shape;shape_named["name"]="x";reject(Json::array({{{"action","create"},{"id","shape-named"},{"patch",shape_named}}}));
 auto bad_lock=shape;bad_lock["locked"]="true";reject(Json::array({{{"action","create"},{"id","bad-lock"},{"patch",bad_lock}}}));
 auto locked_stroke=Json{{"kind","stroke"},{"permission","writers"},{"points",Json::array({{{"x",0},{"y",0}},{{"x",1},{"y",1}}})},{"locked",true}};
 store["stroke-lock"]=locked_stroke;reject(Json::array({{{"action","delete"},{"id","stroke-lock"}}}));
 auto unchanged=store;reject(Json::array({{{"action","patch"},{"id","box"},{"patch",{{"x",3}}}},{{"action","delete"},{"id","stroke-lock"}}}));AGORA_CHECK(store==unchanged);
 store.erase("stroke-lock");
 const Json chart{{"kind","chart"},{"chartType","bar"},{"columns",Json::array({"label","value"})},{"rows",Json::array({Json::array({"A","12"})})},{"x",0},{"y",0},{"width",1},{"height",1},{"permission","writers"}};
 auto chart_created=run(Json::array({{{"action","create"},{"id","chart"},{"patch",chart}}}));AGORA_CHECK(chart_created.items["chart"]==chart);
 auto bad_chart=chart;bad_chart["chartType"]="invalid";reject(Json::array({{{"action","create"},{"id","badchart"},{"patch",bad_chart}}}));
 bad_chart=chart;bad_chart["rows"]=Json::array({Json::array({"only one"})});reject(Json::array({{{"action","create"},{"id","badchart"},{"patch",bad_chart}}}));
 auto volume=shape;volume["shapeType"]="volume-cube";volume["volumeStyle"]="wireframe";auto volume_created=run(Json::array({{{"action","create"},{"id","volume"},{"patch",volume}}}));AGORA_CHECK(volume_created.items["volume"]==volume);
 volume["volumeStyle"]="invalid";reject(Json::array({{{"action","create"},{"id","volume"},{"patch",volume}}}));
 auto moved=run(Json::array({{{"action","translate"},{"ids",Json::array({"box"})},{"dx",3},{"dy",4},{"start",{{"x",0},{"y",0}}},{"end",{{"x",3},{"y",4}}}}}));
 AGORA_CHECK(moved.translations[0]["start"]["x"]==0&&moved.translations[0]["end"]["y"]==4);
 reject(Json::array({{{"action","translate"},{"ids",Json::array({"box"})},{"dx",3},{"dy",4},{"start",{{"x",0},{"y",0}}},{"end",{{"x",9},{"y",4}}}}}));
 AGORA_CHECK(moved.items["box"]["x"]==3&&moved.items["box"]["y"]==4&&moved.only_translations);
 AGORA_CHECK(store["box"]==shape);
 auto patched=run(Json::array({{{"action","patch"},{"id","box"},{"patch",{{"color","red"}}}}}));
 AGORA_CHECK(patched.items["box"]["color"]=="red"&&!patched.only_translations);
 auto removed=run(Json::array({{{"action","delete"},{"id","box"}}}));AGORA_CHECK(removed.items["box"].is_null());
 auto value=Json{{"kind","value"},{"title",""},{"valueType","real"},{"valueMin",0},{"valueMax",1},{"valueStep",0.01},{"valueNumber",0.25},{"valueText",""},{"valueOptions",Json::array({"A","B"})},{"x",0},{"y",0},{"width",0.28},{"height",0.21},{"permission","writers"}};
 AGORA_CHECK(run(Json::array({{{"action","create"},{"id","value"},{"patch",value}}})).items["value"]["valueNumber"]==0.25);
 auto invalid_value=value;invalid_value["valueNumber"]=2;reject(Json::array({{{"action","create"},{"id","bad-value"},{"patch",invalid_value}}}));
 invalid_value=value;invalid_value["valueType"]="integer";invalid_value["valueStep"]=1;reject(Json::array({{{"action","create"},{"id","bad-integer"},{"patch",invalid_value}}}));
 auto code=Json{{"kind","text"},{"renderMode","code"},{"text","print(1)"},{"locked",true},{"permission","writers"}};store["status-code"]=code;
 Json runtime={{"running",true},{"status","running"},{"updatedAt",123}};const std::unordered_set<std::string> executors{"writers"},none;
 auto status=agora::broker::prepare(Json::array({{{"action","patch"},{"id","status-code"},{"patch",{{"runtimeState",runtime}}}}}),read,none,false,&executors,&executors,&executors);
 AGORA_CHECK(status.items["status-code"]["locked"]==true&&status.items["status-code"]["runtimeState"]["status"]=="running");
 reject(Json::array({{{"action","patch"},{"id","status-code"},{"patch",{{"runtimeState",runtime},{"text","changed"}}}}}));
 // Container, image and network objects keep their settings on their own role; executors mirror VM state.
 auto box=shape;box["runtimeRole"]="container";box["containerName"]="web";box["containerCommand"]="";box["containerEnv"]="A=1";store["vm-box"]=box;
 AGORA_CHECK(run(Json::array({{{"action","create"},{"id","vm-box2"},{"patch",box}}})).items["vm-box2"]["containerName"]=="web");
 auto lan=shape;lan["runtimeRole"]="network-switch";lan["networkName"]="lan";lan["networkCidr"]="10.1.0.0/24";
 auto lb=shape;lb["runtimeRole"]="network-lb";lb["lbAlgorithm"]="source-hash";lb["lbPorts"]="tcp 80 8080";lb["lbHealth"]=true;
 auto guard=shape;guard["runtimeRole"]="network-acl";guard["aclDefault"]="deny";guard["aclRules"]="allow in tcp any 80";
 auto edge=shape;edge["runtimeRole"]="network-router";edge["routerNat"]=false;
 auto image=shape;image["runtimeRole"]="container-image";image["imageSource"]="dockerfile";image["dockerfile"]="FROM alpine\n";
 for(const auto& [id,object]:std::vector<std::pair<std::string,Json>>{{"lan",lan},{"lb",lb},{"guard",guard},{"edge",edge},{"img",image}})AGORA_CHECK(run(Json::array({{{"action","create"},{"id",id},{"patch",object}}})).items[id]["runtimeRole"]==object["runtimeRole"]);
 auto misplaced=lan;misplaced["aclRules"]="x";reject(Json::array({{{"action","create"},{"id","bad-net"},{"patch",misplaced}}}));
 misplaced=lb;misplaced["lbAlgorithm"]="least";reject(Json::array({{{"action","create"},{"id","bad-net"},{"patch",misplaced}}}));
 misplaced=edge;misplaced["routerNat"]="yes";reject(Json::array({{{"action","create"},{"id","bad-net"},{"patch",misplaced}}}));
 misplaced=image;misplaced["networkState"]=Json::object();reject(Json::array({{{"action","create"},{"id","bad-net"},{"patch",misplaced}}}));
 misplaced=box;misplaced["networkName"]="x";reject(Json::array({{{"action","create"},{"id","bad-net"},{"patch",misplaced}}}));
 auto mirrored=agora::broker::prepare(Json::array({{{"action","patch"},{"id","vm-box"},{"patch",{{"networkState",{{"networks",Json::array()}}}}}}}),read,none,false,&executors,&executors,&executors);
 AGORA_CHECK(mirrored.items["vm-box"]["networkState"]["networks"].is_array());
 bool settings_denied=false;try{agora::broker::prepare(Json::array({{{"action","patch"},{"id","vm-box"},{"patch",{{"containerState",{{"status","running"}}},{"containerName","x"}}}}}),read,none,false,&executors,&executors,&executors);}catch(const std::invalid_argument&){settings_denied=true;}
 AGORA_CHECK(settings_denied);
 auto logic=shape;logic["runtimeRole"]="logic-lab";
 logic["circuit"]={{"bits",1},{"nodes",Json::array({{{"type","IN"},{"id","A"},{"value",1},{"x",40},{"y",20},{"inputs",Json::object()}}})},{"frames",Json::array({Json::array({1})})},{"time",0}};
 AGORA_CHECK(run(Json::array({{{"action","create"},{"id","lab"},{"patch",logic}}})).items["lab"]["circuit"]["bits"]==1);
 logic["circuit"]["bits"]=20;reject(Json::array({{{"action","create"},{"id","bad-lab"},{"patch",logic}}}));
 auto paas=shape;paas["runtimeRole"]="paas-app";paas["paasPort"]=80;paas["paasRoute"]=8088;paas["paasMemory"]=128;paas["paasInstances"]=2;paas["paasEnv"]="MODE=test";
 AGORA_CHECK(run(Json::array({{{"action","create"},{"id","paas"},{"patch",paas}}})).items["paas"]["paasInstances"]==2);
 paas["paasRoute"]=23;reject(Json::array({{{"action","create"},{"id","bad-paas"},{"patch",paas}}}));
 // Kubernetes objects follow the same rule: settings need write permission, the mirrored state only execute.
 auto deploy=shape;deploy["runtimeRole"]="kube-deployment";deploy["kubeName"]="web";deploy["kubeCommand"]="";deploy["kubeEnv"]="";deploy["kubeReplicas"]=2;deploy["kubePort"]=8080;store["deploy"]=deploy;
 auto service=shape;service["runtimeRole"]="kube-service";service["kubeName"]="web";service["kubePort"]=80;service["kubeTargetPort"]=8080;
 auto pod=shape;pod["runtimeRole"]="kube-pod";pod["kubeName"]="job";pod["kubeCommand"]="sleep 60";pod["kubePort"]=0;
 for(const auto& [id,object]:std::vector<std::pair<std::string,Json>>{{"kd",deploy},{"ks",service},{"kp",pod}})AGORA_CHECK(run(Json::array({{{"action","create"},{"id",id},{"patch",object}}})).items[id]["runtimeRole"]==object["runtimeRole"]);
 for(const auto& [object,field,value]:std::vector<std::tuple<Json,std::string,Json>>{{deploy,"kubeReplicas",13},{deploy,"kubeReplicas",1.5},{deploy,"kubeTargetPort",80},{service,"kubeReplicas",1},{service,"kubePort",70000},{service,"kubeCommand","x"},{pod,"kubeReplicas",1},{box,"kubeName","x"},{box,"kubeState",Json::object()},{deploy,"kubeState","x"}}){
  auto wrong=object;wrong[field]=value;reject(Json::array({{{"action","create"},{"id","bad-kube"},{"patch",wrong}}}));
 }
 auto seen=agora::broker::prepare(Json::array({{{"action","patch"},{"id","deploy"},{"patch",{{"kubeState",{{"phase","ready"},{"pods",Json::array()}}}}}}}),read,none,false,&executors,&executors,&executors);
 AGORA_CHECK(seen.items["deploy"]["kubeState"]["phase"]=="ready");
 settings_denied=false;try{agora::broker::prepare(Json::array({{{"action","patch"},{"id","deploy"},{"patch",{{"kubeState",{{"phase","ready"}}},{"kubeReplicas",5}}}}}),read,none,false,&executors,&executors,&executors);}catch(const std::invalid_argument&){settings_denied=true;}
 AGORA_CHECK(settings_denied);
 // Assembly objects: orders on assemblers, speeds on belts, layouts on placers, provenance on products.
 auto assembler=shape;assembler["runtimeRole"]="assembler";assembler["assemblyLanguage"]="python";
 assembler["assemblyOrders"]=Json::array({{{"id","o1"},{"task","sum a list"},{"status","waiting"},{"at",1},{"round",0}}});
 auto belt=shape;belt["runtimeRole"]="conveyor";belt["conveyorSpeed"]=240;
 auto storage=shape;storage["runtimeRole"]="storage-bin";
 auto placer=shape;placer["runtimeRole"]="placer";placer["layoutMode"]="grid";placer["layoutColumns"]=3;placer["layoutGap"]=24;placer["layoutFit"]=true;
 Json product={{"kind","text"},{"renderMode","code"},{"text","print(1)"},{"language","python"},{"x",0.5},{"y",0.1},{"width",0.26},{"permission","writers"}};
 Json transit={{"path",Json::array({Json::array({0.1,0.1}),Json::array({0.5,0.2})})},{"start",1},{"duration",900}};
 product["assemblyProduct"]={{"assembler","asm"},{"order","o1"},{"stage","placed"},{"transit",transit}};
 for(const auto& [id,object]:std::vector<std::pair<std::string,Json>>{{"asm",assembler},{"belt",belt},{"storage",storage},{"place",placer},{"made",product}})AGORA_CHECK(run(Json::array({{{"action","create"},{"id",id},{"patch",object}}})).items.contains(id));
 for(const auto& [object,field,value]:std::vector<std::tuple<Json,std::string,Json>>{{belt,"assemblyOrders",Json::array()},{assembler,"conveyorSpeed",240},{belt,"conveyorSpeed",5000},{placer,"layoutMode","stack"},{placer,"layoutColumns",13},{placer,"layoutColumns",2.5},{placer,"layoutFit","yes"},{box,"layoutGap",10},
  {assembler,"assemblyOrders",Json::array({{{"id","o1"},{"task","x"},{"status","shipped"}}})},{assembler,"assemblyOrders",Json::array({{{"task","x"},{"status","waiting"}}})},{assembler,"assemblyProduct",product["assemblyProduct"]},{product,"assemblyProduct",{{"stage","done"},{"assembler","asm"},{"order","o1"}}}}){
  auto wrong=object;wrong[field]=value;reject(Json::array({{{"action","create"},{"id","bad-assembly"},{"patch",wrong}}}));
 }
 // 3D CAD: a tree of shapes and the camera, on cad-3d objects only.
 auto cad=shape;cad["runtimeRole"]="cad-3d";
 Json body={{"id","b1"},{"type","box"},{"name","몸체"},{"mode","solid"},{"color","#3498db"},{"pos",{0,0,0}},{"size",{56,24,6}},{"rot",{0,0,0}},{"params",{{"bevel",1.5}}}};
 cad["cadShapes"]=Json::array({{{"id","g1"},{"type","group"},{"name","키링"},{"children",Json::array({body})}}});
 cad["cadView"]={{"yaw",-0.78},{"pitch",0.56},{"distance",145},{"target",{0,0,10}},{"ortho",false},{"gridSize",200},{"snapGrid",1},{"showGrid",true},{"workplaneZ",0}};
 AGORA_CHECK(run(Json::array({{{"action","create"},{"id","cad"},{"patch",cad}}})).items["cad"]["cadShapes"].size()==1);
 for(const auto& [field,value]:std::vector<std::pair<std::string,Json>>{{"cadShapes",Json::array({{{"id","x"},{"type","teapot"}}})},{"cadShapes",Json::array({{{"id","x"},{"type","box"},{"size",{1,0,1}}}})},
  {"cadShapes",Json::array({{{"id","x"},{"type","group"},{"children",Json::array()}}})},{"cadShapes",Json::array({{{"id","x"},{"type","box"},{"color","red"}}})},{"cadShapes","box"},{"cadView",{{"target",{0,0}}}},{"cadView",{{"yaw","left"}}}}){
  auto wrong=cad;wrong[field]=value;reject(Json::array({{{"action","create"},{"id","bad-cad"},{"patch",wrong}}}));
 }
 auto notCad=shape;notCad["cadShapes"]=cad["cadShapes"];reject(Json::array({{{"action","create"},{"id","bad-cad"},{"patch",notCad}}}));
 auto rolewrong=shape;rolewrong["runtimeRole"]="factory";reject(Json::array({{{"action","create"},{"id","bad-assembly"},{"patch",rolewrong}}}));
 auto executor=shape; executor["runtimeRole"]="executor";
 auto accepted=run(Json::array({{{"action","create"},{"id","executor"},{"patch",executor}}}));
 AGORA_CHECK(accepted.items["executor"]["runtimeRole"]=="executor");
 auto timer=shape;
 timer["runtimeRole"]="timer";
 timer["timerDuration"]=300;
 timer["timerRemaining"]=300000;
 timer["timerDeadline"]=0;
 auto created_timer=run(Json::array({{{"action","create"},{"id","timer"},{"patch",timer}}}));
 store["timer"]=created_timer.items["timer"];
 auto started_timer=run(Json::array({{{"action","patch"},{"id","timer"},{"patch",{{"timerDeadline",1795000000000LL}}}}}));
 AGORA_CHECK(started_timer.items["timer"]["timerDeadline"]==1795000000000LL);
 reject(Json::array({{{"action","patch"},{"id","timer"},{"patch",{{"timerRemaining",300001}}}}}));
 auto terminal=shape;terminal["runtimeRole"]="terminal";
 auto connected=run(Json::array({{{"action","create"},{"id","terminal"},{"patch",terminal}}}));
 AGORA_CHECK(connected.items["terminal"]["runtimeRole"]=="terminal");
 auto ide=shape;ide["runtimeRole"]="ide";ide["ideTitle"]="VM IDE";ide["ideRootPath"]="/";ide["ideOpenPath"]="/src/main.py";ide["ideOpenTabs"]=Json::array({"/src/main.py"});
 auto ide_created=run(Json::array({{{"action","create"},{"id","ide"},{"patch",ide}}}));
 AGORA_CHECK(ide_created.items["ide"]["runtimeRole"]=="ide"&&ide_created.items["ide"]["ideOpenPath"]=="/src/main.py");
 auto bad_ide=ide;bad_ide["ideRootPath"]="/../etc";reject(Json::array({{{"action","create"},{"id","bad-ide"},{"patch",bad_ide}}}));
 auto bad_ide_role=shape;bad_ide_role["ideOpenPath"]="/main.py";reject(Json::array({{{"action","create"},{"id","bad-ide-role"},{"patch",bad_ide_role}}}));
 auto desktop=shape;desktop["runtimeRole"]="desktop";desktop["desktopMode"]="shared";desktop["desktopSession"]="review_1";desktop["desktopResolution"]="1280x720";
 auto desk_created=run(Json::array({{{"action","create"},{"id","desktop"},{"patch",desktop}}}));
 AGORA_CHECK(desk_created.items["desktop"]["runtimeRole"]=="desktop"&&desk_created.items["desktop"]["desktopMode"]=="shared");
 auto bad_desk_mode=desktop;bad_desk_mode["desktopMode"]="public";reject(Json::array({{{"action","create"},{"id","bad-desk-mode"},{"patch",bad_desk_mode}}}));
 auto bad_desk_session=desktop;bad_desk_session["desktopSession"]="../escape";reject(Json::array({{{"action","create"},{"id","bad-desk-session"},{"patch",bad_desk_session}}}));
 auto bad_desk_role=shape;bad_desk_role["desktopMode"]="shared";reject(Json::array({{{"action","create"},{"id","bad-desk-role"},{"patch",bad_desk_role}}}));
 auto output=shape;output["runtimeRole"]="output";
 output["runtimeResults"]=Json::array({{{"runId","run-1"},{"codeId","code-1"},{"createdAt",123},{"exitCode",0},{"output","hello\n"},{"timedOut",false},{"truncated",false}}});
 auto saved=run(Json::array({{{"action","create"},{"id","result"},{"patch",output}}}));
 AGORA_CHECK(saved.items["result"]["runtimeResults"][0]["output"]=="hello\n");
 output["runtimeResults"][0]["unknown"]=true;
 reject(Json::array({{{"action","create"},{"id","bad-result"},{"patch",output}}}));
 output["runtimeResults"][0].erase("unknown");
 executor["runtimeRole"]="arbitrary";
 reject(Json::array({{{"action","create"},{"id","invalid-role"},{"patch",executor}}}));
 reject(Json::array({{{"action","create"},{"id","box"},{"patch",shape}}}));
 reject(Json::array({{{"action","patch"},{"id","missing"},{"patch",{{"x",1}}}}}));
 reject(Json::array({{{"action","patch"},{"id","box"},{"patch",{{"permission","admins"}}}}}));
 reject(Json::array({{{"action","patch"},{"id","box"},{"patch",{{"__broker_revision",1}}}}}));
 reject(Json::array({{{"action","patch"},{"id","box"},{"patch",{{"bendPoints",Json::array({{{"x",1},{"y",1}}})},{"bendPointCount",3}}}}}));
 reject(Json::array({{{"action","translate"},{"ids",Json::array({"box","box"})},{"dx",1},{"dy",1}}}));
 Json connector{{"kind","connector"},{"from","box"},{"to","new"},{"permission","writers"}};
 auto graph=run(Json::array({{{"action","create"},{"id","wire"},{"patch",connector}},{{"action","create"},{"id","new"},{"patch",shape}}}));
 AGORA_CHECK(graph.items.size()==2);
 reject(Json::array({{{"action","create"},{"id","wire"},{"patch",connector}}}));
 // Waypoints: connectors only, 1..32 points of finite {t in 0..1, x, y}.
 auto routed=connector;routed["waypoints"]=Json::array({{{"t",0.25},{"x",0.1},{"y",-0.05}},{{"t",0.75},{"x",0},{"y",0.2}}});
 AGORA_CHECK(run(Json::array({{{"action","create"},{"id","routed"},{"patch",routed}},{{"action","create"},{"id","new"},{"patch",shape}}})).items["routed"]["waypoints"].size()==2);
 for(const auto& bad:{Json::array(),Json::array({{{"t",1.5},{"x",0},{"y",0}}}),Json::array({{{"t",0.5},{"x",0}}}),Json::array({{{"t",0.5},{"x",0},{"y",0},{"z",1}}}),Json::array({{{"t",0.5},{"x","0"},{"y",0}}})}){
  auto wrong=routed;wrong["waypoints"]=bad;reject(Json::array({{{"action","create"},{"id","bad-route"},{"patch",wrong}},{{"action","create"},{"id","new"},{"patch",shape}}}));
 }
 auto tooMany=routed;tooMany["waypoints"]=Json::array();for(int i=0;i<33;i++)tooMany["waypoints"].push_back({{"t",0.5},{"x",0},{"y",0}});
 reject(Json::array({{{"action","create"},{"id","bad-route"},{"patch",tooMany}},{{"action","create"},{"id","new"},{"patch",shape}}}));
 auto notConnector=shape;notConnector["waypoints"]=routed["waypoints"];reject(Json::array({{{"action","create"},{"id","bad-route"},{"patch",notConnector}}}));
 Json text{{"kind","text"},{"text","a"},{"permission","writers"},{"automerge_snapshot","base"},{"automerge_changes",Json::array({{{"field","text"},{"change","a"}}})}};
 store["text"]=text;
 auto merged=run(Json::array({{{"action","patch"},{"id","text"},{"patch",{{"text","b"},{"automerge_snapshot","other"},{"automerge_changes",Json::array({{{"field","text"},{"change","b"}}})}}}}}));
 AGORA_CHECK(merged.items["text"]["automerge_snapshot"]=="base"&&merged.items["text"]["automerge_changes"].size()==2);
 auto plain=run(Json::array({{{"action","create"},{"id","plain"},{"patch",{{"kind","note"},{"text","Python-created"},{"permission","writers"}}}}}));
 AGORA_CHECK(plain.items["plain"]["text"]=="Python-created"&&!plain.items["plain"].contains("automerge_snapshot"));
 auto replacement=run(Json::array({{{"action","patch"},{"id","text"},{"patch",{{"text","replacement"}}},{"unset",Json::array({"automerge_snapshot","automerge_changes"})}}}));
 AGORA_CHECK(replacement.items["text"]["text"]=="replacement"&&!replacement.items["text"].contains("automerge_snapshot")&&!replacement.items["text"].contains("automerge_changes"));
 auto malformed=text;malformed.erase("automerge_snapshot");reject(Json::array({{{"action","create"},{"id","malformed"},{"patch",malformed}}}));
 const std::unordered_set<std::string> no_writes,readable{"writers"},executable{"writers"};
 auto denied_readonly=[&](Json ops){bool denied=false;try{agora::broker::prepare(ops,read,no_writes,false,&readable,&executable);}catch(const std::invalid_argument&){denied=true;}AGORA_CHECK(denied);};
 denied_readonly(Json::array({{{"action","patch"},{"id","box"},{"patch",{{"x",4}}}}}));
 denied_readonly(Json::array({{{"action","delete"},{"id","box"}}}));
 denied_readonly(Json::array({{{"action","create"},{"id","readonly-create"},{"patch",shape}}}));
 denied_readonly(Json::array({{{"action","translate"},{"ids",Json::array({"box"})},{"dx",1},{"dy",0}}}));
 store["output"]=output;
 auto output_result=agora::broker::prepare(Json::array({{{"action","patch"},{"id","output"},{"patch",{{"runtimeResults",output["runtimeResults"]}}}}}),read,no_writes,false,&readable,&executable);
 AGORA_CHECK(output_result.items["output"]["runtimeResults"]==output["runtimeResults"]);
 denied_readonly(Json::array({{{"action","patch"},{"id","output"},{"patch",{{"runtimeResults",output["runtimeResults"]},{"x",3}}}}}));
 bool no_execute_denied=false;try{agora::broker::prepare(Json::array({{{"action","patch"},{"id","output"},{"patch",{{"runtimeResults",output["runtimeResults"]}}}}}),read,readable,false,&readable,&no_writes);}catch(const std::invalid_argument&){no_execute_denied=true;}AGORA_CHECK(no_execute_denied);
 Json notebook{{"kind","shape"},{"shapeType","rectangle"},{"runtimeRole","notebook"},{"permission","writers"},{"locked",true},{"notebookCells",Json::array({{{"id","cell1"},{"cellType","code"},{"source","x=1"}}})},{"notebookResults",Json::object()}};
 for(const auto& pair:std::vector<std::pair<std::string,std::string>>{{"가나다","가각다"},{"a😀b","a😃b"},{"", "안녕"}}){auto edit=agora::textdelta::diff(pair.first,pair.second);AGORA_CHECK(agora::textdelta::apply(pair.first,edit)==pair.second);}
 auto fresh_notebook=notebook;fresh_notebook.erase("locked");
 auto new_notebook=run(Json::array({{{"action","create"},{"id","fresh-notebook"},{"patch",fresh_notebook}}}));
 AGORA_CHECK(new_notebook.items["fresh-notebook"]["notebookCells"].size()==1);
 store["fresh-notebook"]=fresh_notebook;
 auto edit=agora::textdelta::diff("x=1","x=2");
 Json edit_operation={{"action","patch"},{"id","fresh-notebook"},{"patch",Json::object()}};
 edit_operation["notebook_edits"]=Json::array();
 edit_operation["notebook_edits"].push_back(Json{{"id","cell1"},{"patch",Json::object()},{"source_delta",edit}});
 auto edited=run(Json::array({edit_operation}));
 AGORA_CHECK(edited.items["fresh-notebook"]["notebookCells"][0]["source"]=="x=2");
 auto stale=edit;stale["base"]="invalid";bool stale_denied=false;
 try{agora::textdelta::apply("x=1",stale);}catch(const std::invalid_argument& e){stale_denied=std::string(e.what())=="CANVAS_TEXT_CONFLICT";}AGORA_CHECK(stale_denied);

 agora::broker::validate(notebook);store["notebook"]=notebook;
 auto notebook_output=agora::broker::prepare(Json::array({{{"action","patch"},{"id","notebook"},{"patch",{{"notebookResults",{{"cell1",{{"outputs",Json::array({{{"output_type","stream"},{"text","1"}}})},{"executionCount",1},{"exitCode",0}}}}}}}}}),read,no_writes,false,&readable,&executable);
 AGORA_CHECK(notebook_output.items["notebook"]["notebookResults"]["cell1"]["executionCount"]==1);
 denied_readonly(Json::array({{{"action","patch"},{"id","notebook"},{"patch",{{"notebookCells",Json::array()}}}}}));
 auto bad_notebook=notebook;bad_notebook["notebookCells"].push_back(bad_notebook["notebookCells"][0]);bool duplicate_denied=false;try{agora::broker::validate(bad_notebook);}catch(const std::invalid_argument&){duplicate_denied=true;}AGORA_CHECK(duplicate_denied);
 store["box"]["__host_version"]=Json::array({1,2});store["box"]["__broker_revision"]=7;
 auto migrated=run(Json::array({{{"action","patch"},{"id","box"},{"patch",{{"x",2}}}}}));
 AGORA_CHECK(!migrated.items["box"].contains("__host_version")&&migrated.expected["box"]==7);
 // In-progress strokes append points after a prefix pinned by its last point.
 store["ink"]=Json{{"kind","stroke"},{"brush","pen"},{"complete",false},{"color","#000000"},{"strokeWidth",3},{"permission","writers"},{"points",Json::array({{{"x",0.1},{"y",0.2},{"pressure",0.5}},{{"x",0.15},{"y",0.25},{"pressure",0.5}}})}};
 const Json more=Json::array({{{"x",0.2},{"y",0.3},{"pressure",0.6}}});
 auto appended=run(Json::array({{{"action","patch"},{"id","ink"},{"patch",Json::object()},{"points_append",{{"from",2},{"last",{{"x",0.15},{"y",0.25},{"pressure",0.5}}},{"points",more}}}}}));
 AGORA_CHECK(appended.items["ink"]["points"].size()==3&&appended.items["ink"]["points"][2]==more[0]&&appended.items["ink"]["points"][0]==store["ink"]["points"][0]);
 auto truncated=run(Json::array({{{"action","patch"},{"id","ink"},{"patch",{{"complete",true}}},{"points_append",{{"from",1},{"last",{{"x",0.1},{"y",0.2},{"pressure",0.5}}},{"points",Json::array()}}}}}));
 AGORA_CHECK(truncated.items["ink"]["points"].size()==1&&truncated.items["ink"]["complete"]==true);
 auto points_conflict=[&](Json append){std::string code;try{run(Json::array({{{"action","patch"},{"id","ink"},{"patch",Json::object()},{"points_append",append}}}));}catch(const std::invalid_argument& e){code=e.what();}return code;};
 AGORA_CHECK(points_conflict({{"from",2},{"last",{{"x",0.15},{"y",0.26},{"pressure",0.5}}},{"points",more}})=="CANVAS_TEXT_CONFLICT");
 AGORA_CHECK(points_conflict({{"from",2},{"last",{{"x",0.15},{"y",0.25}}},{"points",more}})=="CANVAS_TEXT_CONFLICT");
 AGORA_CHECK(points_conflict({{"from",3},{"last",{{"x",0.15},{"y",0.25},{"pressure",0.5}}},{"points",more}})=="CANVAS_TEXT_CONFLICT");
 AGORA_CHECK(points_conflict({{"from",0},{"last",{{"x",0.1},{"y",0.2}}},{"points",more}})=="CANVAS_TEXT_CONFLICT");
 AGORA_CHECK(points_conflict({{"from",2},{"points",more}})=="ITEM_POINTS_DELTA_INVALID");
 reject(Json::array({{{"action","patch"},{"id","ink"},{"patch",{{"points",more}}},{"points_append",{{"from",2},{"last",{{"x",0.15},{"y",0.25},{"pressure",0.5}}},{"points",more}}}}}));
 reject(Json::array({{{"action","patch"},{"id","box"},{"patch",Json::object()},{"points_append",{{"from",1},{"last",{{"x",0},{"y",0}}},{"points",more}}}}}));
 bool readonly_points=false;try{agora::broker::prepare(Json::array({{{"action","patch"},{"id","ink"},{"patch",Json::object()},{"points_append",{{"from",2},{"last",{{"x",0.15},{"y",0.25},{"pressure",0.5}}},{"points",more}}}}}),read,{"readers"},false);}catch(const std::invalid_argument& e){readonly_points=std::string(e.what())=="ITEM_ACCESS_DENIED"||std::string(e.what())=="ITEM_WRITE_DENIED";}AGORA_CHECK(readonly_points);
 // Desmos-style WebGPU math graph object validation.
 Json valid_graph={{"kind","shape"},{"shapeType","rectangle"},{"runtimeRole","graph"},{"graphMode","3d"},{"graphExpressions",Json::array({{{"id","e1"},{"latex","z = sin(x) * cos(y)"},{"color","#7c5ce6"},{"visible",true},{"opacity",0.85},{"style","solid"}},{{"id","e2"},{"latex","a = 1.5"},{"color","#2d70b3"},{"visible",true},{"slider",{{"min",-5},{"max",5},{"step",0.1}}}}})},{"graphView",{{"xMin",-6},{"xMax",6},{"yMin",-6},{"yMax",6},{"zMin",-4},{"zMax",4},{"yaw",0.7},{"pitch",0.55},{"distance",14},{"showAxes",true},{"showGrid",true},{"showLabels",true},{"edgeFade",true},{"wireframe3d",false},{"surfaceQuality","balanced"}}},{"x",0.2},{"y",0.2},{"width",0.44},{"height",0.36},{"shadowEnabled",false},{"permission","writers"}};
 agora::broker::validate(valid_graph);
 auto bad_graph_mode=valid_graph;bad_graph_mode["graphMode"]="4d";
 bool graph_mode_rejected=false;try{agora::broker::validate(bad_graph_mode);}catch(const std::invalid_argument& e){graph_mode_rejected=std::string(e.what())=="ITEM_GRAPH_INVALID";}AGORA_CHECK(graph_mode_rejected);
 Json non_graph_with_fields={{"kind","shape"},{"shapeType","rectangle"},{"runtimeRole","terminal"},{"graphMode","2d"},{"x",0.1},{"y",0.1},{"width",0.3},{"height",0.3},{"permission","writers"}};
 bool non_graph_rejected=false;try{agora::broker::validate(non_graph_with_fields);}catch(const std::invalid_argument& e){non_graph_rejected=std::string(e.what())=="ITEM_GRAPH_INVALID";}AGORA_CHECK(non_graph_rejected);
}
int main(){return runTest("server authoritative operations, ACL, graph and CRDT union",operations);}
