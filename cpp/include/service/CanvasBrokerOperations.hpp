#include "service/CanvasTextDelta.hpp"
#include "service/CanvasPresentation.hpp"
#include "service/CanvasProject.hpp"
#include "service/CanvasNotebookValidation.hpp"
#include "service/CanvasValueValidation.hpp"
#include "service/CanvasWorkspaceFiles.hpp"
#pragma once
#include "service/CanvasQueryRules.hpp"
#include "service/CanvasQuestion.hpp"
#include <algorithm>
#include <functional>
#include <map>
#include <cmath>
#include <optional>
namespace agora::broker {
using Json=nlohmann::json;
struct Mutation {Json items=Json::object(),previous=Json::object(),expected=Json::object(),translations=Json::array();bool only_translations=true;};
inline const std::unordered_set<std::string>& objectFields(){
 static const std::unordered_set<std::string> fields={"circuit","paasPort","paasRoute","paasMemory","paasInstances","paasEnv","assemblyLanguage","assemblyOrders","assemblyProduct","conveyorSpeed","layoutMode","layoutColumns","layoutGap","layoutFit","containerName","containerCommand","containerEnv","containerState","imageSource","imageName","dockerfile","imageState","networkName","networkCidr","routerNat","lbAlgorithm","lbPorts","lbHealth","aclDefault","aclRules","networkState","kubeName","kubeCommand","kubeEnv","kubeReplicas","kubePort","kubeTargetPort","kubeState","timerDuration","timerRemaining","timerDeadline","frameId","frameRoles","frameEnv","animationPriority","frameOrder","frameLinkPriority","portfolioCursor","animation","animationPlayback","portfolioPages","portfolioDescription","projectType","projectBoard","projectIssueType","projectStatus","projectRequestedStatus","projectAssignee","projectPriority","projectStart","projectDue","projectParent","projectDependencies","projectSprint","projectPoints","projectRank","projectHistory","projectConfig","notebookCells","notebookResults","notebookCellIds","notebookId","notebookCell","notebookResult","valueType","valueNumber","valueMin","valueMax","valueStep","valueText","valueOptions","pdfPage","mediaState","mediaLoop","runtimeState","questionType","questionPrompt","questionOptions","questionAnswer","questionSubmitted","questionMaxScore","questionScore","questionFeedback","questionVersion","questionGradedVersion","kind","text","code","formula","format","filename","language","shapeType","visualStyle","volumeStyle","chartType","color","fill","permission","groupId","src","url","title","mediaType","from","to","fromPort","toPort","startHead","endHead","brush","embedUrl","videoId","renderMode","label","labelMode","groupTitle","thumbnail","cornerStyle","runtimeRole","runtimeResults","shadowBlur","shadowOpacity","shadowOffsetX","shadowOffsetY","depth","x","y","width","height","rotation","fontSize","strokeWidth","bend","opacity","contentScale","contentScaleX","contentScaleY","bendPointCount","headSize","vertexCount","fillOpacity","sketchFillOpacity","points","rows","columns","simulatePressure","complete","strokeEnabled","shadowEnabled","locked","imageFrameEnabled","bendPoints","waypoints","cadShapes","cadView","members","channelType","name","order","categoryId","ideTitle","ideRootPath","ideOpenPath","ideOpenTabs","desktopMode","desktopSession","desktopResolution","graphMode","graphExpressions","graphView","automerge_snapshot","automerge_changes"};
 return fields;
}
// Containers, their images, the network functions around them (switch, router,
// load balancer, ACL) and Kubernetes objects (Deployment, Service, Pod). Settings stay on the object of their role; the *State fields
// are small mirrors of the canvas VM or cluster written by members who may execute.
inline bool containerRole(const std::string& role){
 return role=="paas-app"||role=="container"||role=="container-image"||role=="network-switch"||role=="network-router"||role=="network-lb"||role=="network-acl"||
  role=="kube-deployment"||role=="kube-service"||role=="kube-pod";
}
inline void validateContainerObject(const Json& item){
 const auto role=item.value("runtimeRole",std::string());
 const auto text=[&](const char* field,std::size_t limit,const std::string& owner){
  if(!item.contains(field))return;
  if((owner!="*"&&role!=owner)||!item[field].is_string()||item[field].get<std::string>().size()>limit)throw std::invalid_argument("ITEM_CONTAINER_INVALID");
 };
 const auto flag=[&](const char* field,const std::string& owner){
  if(item.contains(field)&&(role!=owner||!item[field].is_boolean()))throw std::invalid_argument("ITEM_CONTAINER_INVALID");
 };
 const auto state=[&](const char* field,bool allowed,std::size_t limit){
  if(item.contains(field)&&!item[field].is_null()&&(!allowed||!item[field].is_object()||item[field].dump().size()>limit))throw std::invalid_argument("ITEM_CONTAINER_INVALID");
 };
 const bool network=role.rfind("network-",0)==0&&containerRole(role);
 text("containerName",320,"container");text("containerCommand",16384,"container");text("containerEnv",160000,"container");
 text("imageSource",16,"container-image");text("imageName",1024,"container-image");text("dockerfile",262144,"container-image");
 text("networkCidr",18,"network-switch");text("lbAlgorithm",16,"network-lb");text("lbPorts",32000,"network-lb");
 text("aclDefault",8,"network-acl");text("aclRules",32000,"network-acl");
 if(item.contains("networkName")&&(!network||!item["networkName"].is_string()||item["networkName"].get<std::string>().size()>320))throw std::invalid_argument("ITEM_CONTAINER_INVALID");
 flag("routerNat","network-router");flag("lbHealth","network-lb");
 if(item.contains("imageSource")&&item["imageSource"]!="registry"&&item["imageSource"]!="dockerfile")throw std::invalid_argument("ITEM_CONTAINER_INVALID");
 if(item.contains("lbAlgorithm")&&item["lbAlgorithm"]!="round-robin"&&item["lbAlgorithm"]!="random"&&item["lbAlgorithm"]!="source-hash")throw std::invalid_argument("ITEM_CONTAINER_INVALID");
 if(item.contains("aclDefault")&&item["aclDefault"]!="allow"&&item["aclDefault"]!="deny")throw std::invalid_argument("ITEM_CONTAINER_INVALID");
 // A frame that builds its code into an image holds the state of that image, with a compiler's messages.
 const bool frame=item.value("kind",std::string())=="frame";
 state("containerState",role=="container",4096);state("imageState",role=="container-image"||frame,frame?8192:4096);
 state("networkState",network||role=="container",16384);
 const bool deployment=role=="kube-deployment",service=role=="kube-service",workload=deployment||role=="kube-pod";
 const auto kube_text=[&](const char* field,std::size_t limit,bool allowed){if(item.contains(field)&&!allowed)throw std::invalid_argument("ITEM_CONTAINER_INVALID");text(field,limit,"*");};
 // 0 as a port means none was given yet.
 const auto number=[&](const char* field,std::int64_t limit,bool allowed){
  if(item.contains(field)&&(!allowed||!item[field].is_number_integer()||item[field]<0||item[field]>limit))throw std::invalid_argument("ITEM_CONTAINER_INVALID");
 };
 kube_text("kubeName",320,workload||service);kube_text("kubeCommand",16384,workload);kube_text("kubeEnv",160000,workload);
 number("kubeReplicas",12,deployment);number("kubePort",65535,workload||service);number("kubeTargetPort",65535,service);
 const bool paas=role=="paas-app";
 text("paasEnv",32768,"paas-app");
 number("paasPort",65535,paas);number("paasRoute",65535,paas);
 number("paasMemory",2048,paas);number("paasInstances",12,paas);
 if(paas&&(item.value("paasPort",80)<1||item.value("paasRoute",8088)<1024||item.value("paasMemory",128)<32||item.value("paasInstances",1)<1))throw std::invalid_argument("ITEM_CONTAINER_INVALID");
 state("kubeState",workload||service,32768);
}
// Assembly objects (FE canvas/assembly): an assembler holds orders for agents, a belt its
// speed, a placer how it lays out what it holds. A product carries the order it answers and
// the ride it took. Shapes and sizes only; what the orders mean is the canvas's business.
// 3D CAD objects (FE canvas/cad/cadModel.js validCadItem): a tree of solids and holes, and
// the camera it is seen from. Shapes and sizes only; the geometry is the FE's business.
inline bool cadVector(const Json& value,bool positive=false){
 if(!value.is_array()||value.size()!=3)return false;
 for(const auto& v:value)if(!v.is_number()||!std::isfinite(v.get<double>())||(positive&&v.get<double>()<=0))return false;
 return true;
}
inline bool cadShapeValid(const Json& shape,int depth){
 static const std::unordered_set<std::string> types={"box","cylinder","sphere","cone","roof","wedge","pyramid","torus","half-sphere","polygon","tube","star"};
 if(!shape.is_object()||depth>6)return false;
 if(!shape.contains("id")||!shape["id"].is_string()||shape["id"].get<std::string>().empty()||shape["id"].get<std::string>().size()>192)return false;
 if(!shape.contains("type")||!shape["type"].is_string())return false;
 const auto type=shape["type"].get<std::string>();
 if(type!="group"&&!types.count(type))return false;
 if(shape.contains("mode")&&!shape["mode"].is_null()&&shape["mode"]!="solid"&&shape["mode"]!="hole")return false;
 if(shape.contains("color")&&!shape["color"].is_null()){
  if(!shape["color"].is_string())return false;
  const auto color=shape["color"].get<std::string>();
  if(color.size()!=7||color[0]!='#'||color.find_first_not_of("0123456789abcdefABCDEF",1)!=std::string::npos)return false;
 }
 for(const auto* key:{"pos","rot"})if(shape.contains(key)&&!shape[key].is_null()&&!cadVector(shape[key]))return false;
 if(shape.contains("size")&&!shape["size"].is_null()&&!cadVector(shape["size"],true))return false;
 if(type=="group"){
  if(!shape.contains("children")||!shape["children"].is_array()||shape["children"].empty()||shape["children"].size()>32)return false;
  for(const auto& child:shape["children"])if(!cadShapeValid(child,depth+1))return false;
 }
 return true;
}
inline void validateCadObject(const Json& item){
 if(!item.contains("cadShapes")&&!item.contains("cadView"))return;
 const auto bad=[]{throw std::invalid_argument("ITEM_CAD_INVALID");};
 if(item.value("runtimeRole",std::string())!="cad-3d")bad();
 if(item.contains("cadShapes")&&!item["cadShapes"].is_null()){
  const auto& shapes=item["cadShapes"];
  // The FE counts 131072 characters; names may be Korean, three bytes each here.
  if(!shapes.is_array()||shapes.size()>96||shapes.dump().size()>393216)bad();
  for(const auto& shape:shapes)if(!cadShapeValid(shape,0))bad();
 }
 if(item.contains("cadView")&&!item["cadView"].is_null()){
  const auto& view=item["cadView"];
  if(!view.is_object()||view.dump().size()>2048)bad();
  for(const auto* key:{"yaw","pitch","distance","gridSize","snapGrid","workplaneZ"})
   if(view.contains(key)&&!view[key].is_null()&&(!view[key].is_number()||!std::isfinite(view[key].get<double>())))bad();
  if(view.contains("target")&&!view["target"].is_null()&&!cadVector(view["target"]))bad();
 }
}
inline bool assemblyRole(const std::string& role){return role=="assembler"||role=="conveyor"||role=="storage-bin"||role=="placer";}
inline void validateAssemblyObject(const Json& item){
 const auto role=item.value("runtimeRole",std::string());
 const auto bad=[]{throw std::invalid_argument("ITEM_ASSEMBLY_INVALID");};
 const auto text=[](const Json& value,std::size_t limit){return value.is_string()&&value.get<std::string>().size()<=limit;};
 const auto number=[](const Json& value,double low,double high){return value.is_number()&&value.get<double>()>=low&&value.get<double>()<=high;};
 if(item.contains("assemblyLanguage")&&(role!="assembler"||!text(item["assemblyLanguage"],32)||item["assemblyLanguage"].get<std::string>().empty()))bad();
 if(item.contains("assemblyOrders")){
  const auto& orders=item["assemblyOrders"];
  if(role!="assembler"||!orders.is_array()||orders.size()>24||orders.dump().size()>400000)bad();
  for(const auto& order:orders){
   if(!order.is_object()||!order.contains("id")||!text(order["id"],40)||!order.contains("task")||!text(order["task"],16000)||!order.contains("status")||!order["status"].is_string())bad();
   const auto status=order["status"].get<std::string>();
   if(status!="waiting"&&status!="coding"&&status!="review"&&status!="revise"&&status!="placed")bad();
   if((order.contains("feedback")&&!text(order["feedback"],8000))||(order.contains("productId")&&!text(order["productId"],128))||(order.contains("agent")&&!text(order["agent"],400)))bad();
  }
 }
 if(item.contains("assemblyProduct")){
  const auto& product=item["assemblyProduct"];
  if(assemblyRole(role)||!product.is_object()||product.dump().size()>16384||!product.contains("stage")||!product["stage"].is_string())bad();
  if(product.contains("carrier")&&!text(product["carrier"],128))bad();
  const auto stage=product["stage"].get<std::string>();
  if(stage!="review"&&stage!="revise"&&stage!="placed")bad();
  if(!product.contains("assembler")||!text(product["assembler"],128)||!product.contains("order")||!text(product["order"],40))bad();
 }
 if(item.contains("conveyorSpeed")&&(role!="conveyor"||!number(item["conveyorSpeed"],40,1200)))bad();
 if(item.contains("layoutMode")&&(role!="placer"||!item["layoutMode"].is_string()||(item["layoutMode"]!="grid"&&item["layoutMode"]!="row"&&item["layoutMode"]!="column")))bad();
 if(item.contains("layoutColumns")&&(role!="placer"||!item["layoutColumns"].is_number_integer()||item["layoutColumns"]<1||item["layoutColumns"]>12))bad();
 if(item.contains("layoutGap")&&(role!="placer"||!number(item["layoutGap"],0,400)))bad();
 if(item.contains("layoutFit")&&(role!="placer"||!item["layoutFit"].is_boolean()))bad();
}
inline void validate(const Json& item){
 static const std::unordered_set<std::string> kinds={"frame","portfolio","project","text","note","code","math","shape","table","chart","question","value","image","link","connector","stroke","pdf","user-group","channel"};
 const auto& fields=objectFields();
 if(!item.is_object()||!kinds.count(item.value("kind","")))throw std::invalid_argument("ITEM_KIND_INVALID");
 // Chat/call channels and channel categories are footprint-free items; a text
 // channel's messages are its comment thread (see CanvasQueryService chat).
 const bool channel=item.value("kind","")=="channel";
 if(channel||item.contains("channelType")||item.contains("name")||item.contains("order")||item.contains("categoryId")){
  if(!channel||!item.contains("channelType")||!item["channelType"].is_string())throw std::invalid_argument("ITEM_CHANNEL_INVALID");
  const auto type=item["channelType"].get<std::string>();
  if(type!="text"&&type!="voice"&&type!="category")throw std::invalid_argument("ITEM_CHANNEL_INVALID");
  if(!item.contains("name")||!item["name"].is_string()||item["name"].get<std::string>().empty()||item["name"].get<std::string>().size()>200)throw std::invalid_argument("ITEM_CHANNEL_INVALID");
  if(!item.contains("order")||!item["order"].is_number())throw std::invalid_argument("ITEM_CHANNEL_INVALID");
  if(item.contains("categoryId")&&(type=="category"||!item["categoryId"].is_string()||item["categoryId"].get<std::string>().empty()||item["categoryId"].get<std::string>().size()>128))throw std::invalid_argument("ITEM_CHANNEL_INVALID");
 }
 agora::presentation::validate(item);
 for(const auto& field:item.items()){
  if(!fields.count(field.key()))throw std::invalid_argument("ITEM_FIELD_INVALID");
  if(field.value().is_number()&&!std::isfinite(field.value().get<double>()))throw std::invalid_argument("ITEM_NUMBER_INVALID");
 }
 for(const auto* field:{"valueNumber","valueMin","valueMax","valueStep","pdfPage","x","y","width","height","rotation","fontSize","strokeWidth","depth","shadowBlur","shadowOpacity","shadowOffsetX","shadowOffsetY","bend","opacity","contentScale","contentScaleX","contentScaleY","bendPointCount","headSize","vertexCount","fillOpacity","sketchFillOpacity"})if(item.contains(field)&&!item[field].is_number())throw std::invalid_argument("ITEM_NUMBER_INVALID");
 for(const auto* field:{"width","height","fontSize","strokeWidth"})if(item.contains(field)&&item[field].get<double>()<=0)throw std::invalid_argument("ITEM_SIZE_INVALID");
 if(item.contains("mediaLoop")&&(item.value("kind","")!="link"||!item["mediaLoop"].is_boolean()))throw std::invalid_argument("ITEM_MEDIA_STATE_INVALID");
 if(item.contains("locked")&&!item["locked"].is_boolean())throw std::invalid_argument("ITEM_LOCK_INVALID");
 if(item.contains("volumeStyle")&&(!item["volumeStyle"].is_string()||(item["volumeStyle"]!="solid"&&item["volumeStyle"]!="wireframe")))throw std::invalid_argument("ITEM_VOLUME_STYLE_INVALID");
 if(item.contains("runtimeRole")&&(item.value("kind","")!="shape"||!item["runtimeRole"].is_string()||(item["runtimeRole"]!="executor"&&item["runtimeRole"]!="output"&&item["runtimeRole"]!="terminal"&&item["runtimeRole"]!="desktop"&&item["runtimeRole"]!="notebook"&&item["runtimeRole"]!="notebook-cell"&&item["runtimeRole"]!="timer"&&item["runtimeRole"]!="ide"&&item["runtimeRole"]!="logic-lab"&&item["runtimeRole"]!="graph"&&item["runtimeRole"]!="cad-3d"&&!containerRole(item["runtimeRole"].get<std::string>())&&!assemblyRole(item["runtimeRole"].get<std::string>()))))throw std::invalid_argument("ITEM_RUNTIME_ROLE_INVALID");
 if(item.value("runtimeRole","")=="logic-lab"){
  const auto invalid=[](){throw std::invalid_argument("ITEM_CIRCUIT_INVALID");};
  if(!item.contains("circuit")||!item["circuit"].is_object())invalid();
  const auto& c=item["circuit"];
  auto bounded=[](const Json& obj,const char* field,int max){return obj.contains(field)&&obj[field].is_number_integer()&&obj[field]>=0&&obj[field]<=max;};
  if(c.size()!=4||!bounded(c,"bits",16)||c["bits"]==0||!c.contains("time")||!c["time"].is_number_integer()||c["time"]<0||
     !c.contains("nodes")||!c["nodes"].is_array()||c["nodes"].size()>64||!c.contains("frames")||!c["frames"].is_array()||c["frames"].size()>32||c.dump().size()>48000)invalid();
  static const std::unordered_set<std::string> types={"IN","OUT","CLOCK","AND","OR","NOT","XOR","NAND","NOR","XNOR","BUFFER","FULL-ADDER","MUX","DFF"};
  std::unordered_set<std::string> names;
  const int mask=(1<<c["bits"].get<int>())-1;
  std::size_t signals=0;
  for(const auto& gate:c["nodes"]){
   if(!gate.is_object()||gate.size()!=6||!gate.contains("id")||!gate["id"].is_string()||!gate.contains("type")||!gate["type"].is_string()||
      !bounded(gate,"x",4000)||!bounded(gate,"y",3000)||!gate.contains("inputs")||!gate["inputs"].is_object()||gate["inputs"].size()>3)invalid();
   const auto name=gate["id"].get<std::string>(),type=gate["type"].get<std::string>();
   if(!types.count(type)||name.empty()||name.size()>16||!names.insert(name).second||
      !bounded(gate,"value",type=="CLOCK"?1:mask)&&!(type=="DFF"&&gate.contains("value")&&gate["value"].is_null()))invalid();
   for(const auto& source:gate["inputs"])if(!source.is_string()||source.get<std::string>().size()>24)invalid();
   signals+=type=="FULL-ADDER"?2:1;
  }
  for(const auto& row:c["frames"]){
   if(!row.is_array()||row.size()!=signals)invalid();
   for(const auto& bit:row)if(!bit.is_null()&&(!bit.is_number_integer()||bit<0||bit>mask))invalid();
  }
 }else if(item.contains("circuit"))throw std::invalid_argument("ITEM_CIRCUIT_INVALID");
 validateContainerObject(item);
 validateAssemblyObject(item);
 validateCadObject(item);
 const bool graph=item.value("runtimeRole","")=="graph";
 if(graph||item.contains("graphMode")||item.contains("graphExpressions")||item.contains("graphView")){
  if(!graph)throw std::invalid_argument("ITEM_GRAPH_INVALID");
  if(item.contains("graphMode")&&(!item["graphMode"].is_string()||(item["graphMode"]!="2d"&&item["graphMode"]!="3d")))throw std::invalid_argument("ITEM_GRAPH_INVALID");
  if(item.contains("graphExpressions")){
   const auto& exprs=item["graphExpressions"];
   if(!exprs.is_array()||exprs.size()>32||exprs.dump().size()>65536)throw std::invalid_argument("ITEM_GRAPH_INVALID");
   static const std::unordered_set<std::string> expr_fields={"id","latex","color","visible","lineWidth","opacity","style","domain","slider"};
   for(const auto& entry:exprs){
    if(!entry.is_object())throw std::invalid_argument("ITEM_GRAPH_INVALID");
    for(const auto& field:entry.items())if(!expr_fields.count(field.key()))throw std::invalid_argument("ITEM_GRAPH_INVALID");
    if(!entry.contains("id")||!entry["id"].is_string()||entry["id"].get<std::string>().empty()||entry["id"].get<std::string>().size()>64)throw std::invalid_argument("ITEM_GRAPH_INVALID");
    if(!entry.contains("latex")||!entry["latex"].is_string()||entry["latex"].get<std::string>().size()>1000)throw std::invalid_argument("ITEM_GRAPH_INVALID");
    if(entry.contains("color")&&(!entry["color"].is_string()||entry["color"].get<std::string>().size()>32))throw std::invalid_argument("ITEM_GRAPH_INVALID");
    if(entry.contains("visible")&&!entry["visible"].is_boolean())throw std::invalid_argument("ITEM_GRAPH_INVALID");
    if(entry.contains("lineWidth")&&(!entry["lineWidth"].is_number()||!std::isfinite(entry["lineWidth"].get<double>())||entry["lineWidth"].get<double>()<0.5||entry["lineWidth"].get<double>()>12.0))throw std::invalid_argument("ITEM_GRAPH_INVALID");
    if(entry.contains("opacity")&&(!entry["opacity"].is_number()||!std::isfinite(entry["opacity"].get<double>())||entry["opacity"].get<double>()<0.0||entry["opacity"].get<double>()>1.0))throw std::invalid_argument("ITEM_GRAPH_INVALID");
    if(entry.contains("style")&&(!entry["style"].is_string()||(entry["style"]!="solid"&&entry["style"]!="dashed"&&entry["style"]!="dotted"&&entry["style"]!="wireframe")))throw std::invalid_argument("ITEM_GRAPH_INVALID");
    if(entry.contains("domain")&&!entry["domain"].is_null()){
     if(!entry["domain"].is_array()||entry["domain"].size()!=2||!entry["domain"][0].is_number()||!entry["domain"][1].is_number()||!std::isfinite(entry["domain"][0].get<double>())||!std::isfinite(entry["domain"][1].get<double>()))throw std::invalid_argument("ITEM_GRAPH_INVALID");
    }
    if(entry.contains("slider")&&!entry["slider"].is_null()){
     const auto& sl=entry["slider"];
     if(!sl.is_object()||!sl.contains("min")||!sl.contains("max")||!sl["min"].is_number()||!sl["max"].is_number()||!std::isfinite(sl["min"].get<double>())||!std::isfinite(sl["max"].get<double>()))throw std::invalid_argument("ITEM_GRAPH_INVALID");
     if(sl.contains("step")&&(!sl["step"].is_number()||!std::isfinite(sl["step"].get<double>())||sl["step"].get<double>()<0.0))throw std::invalid_argument("ITEM_GRAPH_INVALID");
    }
   }
  }
  if(item.contains("graphView")){
   const auto& view=item["graphView"];
   if(!view.is_object()||view.dump().size()>2048)throw std::invalid_argument("ITEM_GRAPH_INVALID");
   static const std::unordered_set<std::string> view_num={"xMin","xMax","yMin","yMax","zMin","zMax","yaw","pitch","distance"};
   static const std::unordered_set<std::string> view_bool={"showAxes","showGrid","showLabels","polarGrid","edgeFade","wireframe3d"};
   for(const auto& field:view.items()){
    if(view_num.count(field.key())){if(!field.value().is_number()||!std::isfinite(field.value().get<double>()))throw std::invalid_argument("ITEM_GRAPH_INVALID");}
    else if(view_bool.count(field.key())){if(!field.value().is_boolean())throw std::invalid_argument("ITEM_GRAPH_INVALID");}
    else if(field.key()=="surfaceQuality"){if(!field.value().is_string()||(field.value()!="fast"&&field.value()!="balanced"&&field.value()!="high"))throw std::invalid_argument("ITEM_GRAPH_INVALID");}
    else throw std::invalid_argument("ITEM_GRAPH_INVALID");
   }
  }
 }
 const bool ide=item.value("runtimeRole","")=="ide";
 if(ide||item.contains("ideTitle")||item.contains("ideRootPath")||item.contains("ideOpenPath")||item.contains("ideOpenTabs")){
  if(!ide)throw std::invalid_argument("ITEM_IDE_INVALID");
  if(item.contains("ideTitle")&&(!item["ideTitle"].is_string()||item["ideTitle"].get<std::string>().size()>160))throw std::invalid_argument("ITEM_IDE_INVALID");
  if(item.contains("ideRootPath")&&!agora::workspace::path(item["ideRootPath"]))throw std::invalid_argument("ITEM_IDE_INVALID");
  if(item.contains("ideOpenPath")&&(!item["ideOpenPath"].is_string()||(!item["ideOpenPath"].get<std::string>().empty()&&!agora::workspace::path(item["ideOpenPath"]))))throw std::invalid_argument("ITEM_IDE_INVALID");
  if(item.contains("ideOpenTabs")){
   if(!item["ideOpenTabs"].is_array()||item["ideOpenTabs"].size()>16)throw std::invalid_argument("ITEM_IDE_INVALID");
   for(const auto& tab:item["ideOpenTabs"])if(!agora::workspace::path(tab))throw std::invalid_argument("ITEM_IDE_INVALID");
  }
 }
 const bool desktop=item.value("runtimeRole","")=="desktop";
 if(desktop||item.contains("desktopMode")||item.contains("desktopSession")||item.contains("desktopResolution")){
  if(!desktop)throw std::invalid_argument("ITEM_DESKTOP_INVALID");
  if(item.contains("desktopMode")&&(!item["desktopMode"].is_string()||(item["desktopMode"]!="private"&&item["desktopMode"]!="shared")))throw std::invalid_argument("ITEM_DESKTOP_INVALID");
  if(item.contains("desktopSession")){
   if(!item["desktopSession"].is_string())throw std::invalid_argument("ITEM_DESKTOP_INVALID");
   const auto& sid=item["desktopSession"].get<std::string>();
   if(sid.empty()||sid.size()>64)throw std::invalid_argument("ITEM_DESKTOP_INVALID");
   for(unsigned char ch:sid)if(!((ch>='a'&&ch<='z')||(ch>='A'&&ch<='Z')||(ch>='0'&&ch<='9')||ch=='_'||ch=='-'))throw std::invalid_argument("ITEM_DESKTOP_INVALID");
  }
  if(item.contains("desktopResolution")&&(!item["desktopResolution"].is_string()||(item["desktopResolution"]!="1024x768"&&item["desktopResolution"]!="1280x720"&&item["desktopResolution"]!="1600x900"&&item["desktopResolution"]!="1920x1080")))throw std::invalid_argument("ITEM_DESKTOP_INVALID");
 }
 const bool timer=item.value("runtimeRole","")=="timer";
 if(timer||item.contains("timerDuration")||item.contains("timerRemaining")||item.contains("timerDeadline")){
  if(!timer)throw std::invalid_argument("ITEM_TIMER_INVALID");
  for(const auto* field:{"timerDuration","timerRemaining","timerDeadline"})
   if(!item.contains(field)||!item[field].is_number_integer()||item[field].get<double>()<0||item[field].get<double>()>9007199254740991.0)
    throw std::invalid_argument("ITEM_TIMER_INVALID");
  const auto duration=item["timerDuration"].get<double>();
  if(duration<1||duration>86400||item["timerRemaining"].get<double>()>duration*1000)
   throw std::invalid_argument("ITEM_TIMER_INVALID");
 }
 if(item.contains("runtimeResults")) {
  const auto& results=item["runtimeResults"];
  if(item.value("runtimeRole","")!="output"||!results.is_array()||results.size()>32||results.dump().size()>524288)throw std::invalid_argument("ITEM_RUNTIME_RESULT_INVALID");
  static const std::unordered_set<std::string> result_fields={"runId","codeId","createdAt","output","error","exitCode","timedOut","truncated"};
  for(const auto& entry:results){
   if(!entry.is_object()||!entry.contains("runId")||!entry["runId"].is_string()||entry["runId"].get<std::string>().size()>256||!entry.contains("codeId")||!entry["codeId"].is_string()||entry["codeId"].get<std::string>().size()>128||!entry.contains("createdAt")||!entry["createdAt"].is_number_integer()||entry["createdAt"].get<long long>()<0)throw std::invalid_argument("ITEM_RUNTIME_RESULT_INVALID");
   for(const auto& field:entry.items())if(!result_fields.count(field.key()))throw std::invalid_argument("ITEM_RUNTIME_RESULT_INVALID");
   for(const auto* field:{"output","error"})if(entry.contains(field)&&!entry[field].is_string())throw std::invalid_argument("ITEM_RUNTIME_RESULT_INVALID");
   if(entry.contains("exitCode")&&!entry["exitCode"].is_number_integer())throw std::invalid_argument("ITEM_RUNTIME_RESULT_INVALID");
   for(const auto* field:{"timedOut","truncated"})if(entry.contains(field)&&!entry[field].is_boolean())throw std::invalid_argument("ITEM_RUNTIME_RESULT_INVALID");
  }
 }
 agora::notebook::validate(item);
 agora::question::validate(item);
 agora::value::validate(item);
 agora::project::validate(item);
 agora::shared::validate(item);
 if(item.contains("pdfPage")&&(item.value("kind","")!="pdf"||!item["pdfPage"].is_number_integer()||item["pdfPage"].get<long long>()<1||item["pdfPage"].get<long long>()>1000000))throw std::invalid_argument("ITEM_PDF_PAGE_INVALID");
 if(item.value("kind","")=="chart"){
  static const std::unordered_set<std::string> chart_types={"bar","line","area","pie","donut","scatter"};
  if(!item.contains("chartType")||!item["chartType"].is_string()||!chart_types.count(item["chartType"].get<std::string>()))throw std::invalid_argument("ITEM_CHART_TYPE_INVALID");
  if(item.contains("title")&&(!item["title"].is_string()||item["title"].get<std::string>().size()>480))throw std::invalid_argument("ITEM_CHART_DATA_INVALID");
  if(!item.contains("columns")||!item["columns"].is_array()||item["columns"].size()<2||item["columns"].size()>12||!item.contains("rows")||!item["rows"].is_array()||item["rows"].empty()||item["rows"].size()>100)throw std::invalid_argument("ITEM_CHART_DATA_INVALID");
  for(const auto& cell:item["columns"])if(!cell.is_string()||cell.get<std::string>().size()>4000)throw std::invalid_argument("ITEM_CHART_DATA_INVALID");
  for(const auto& row:item["rows"]){if(!row.is_array()||row.size()!=item["columns"].size())throw std::invalid_argument("ITEM_CHART_DATA_INVALID");for(const auto& cell:row)if(!cell.is_string()||cell.get<std::string>().size()>4000)throw std::invalid_argument("ITEM_CHART_DATA_INVALID");}
  if(item["columns"].dump().size()+item["rows"].dump().size()>300000)throw std::invalid_argument("ITEM_CHART_DATA_INVALID");
 }
 // Points a connector passes through, in order: t along its objects' centre line, x/y offset (FE connectors/waypoints.js).
 if(item.contains("waypoints")){
  const auto& points=item["waypoints"];
  if(item.value("kind","")!="connector"||!points.is_array()||points.empty()||points.size()>32)throw std::invalid_argument("ITEM_WAYPOINTS_INVALID");
  for(const auto& point:points){
   if(!point.is_object()||point.size()!=3)throw std::invalid_argument("ITEM_WAYPOINTS_INVALID");
   for(const auto* key:{"t","x","y"})if(!point.contains(key)||!point[key].is_number()||!std::isfinite(point[key].get<double>()))throw std::invalid_argument("ITEM_WAYPOINTS_INVALID");
   const double t=point["t"].get<double>();
   if(t<0||t>1||std::abs(point["x"].get<double>())>100||std::abs(point["y"].get<double>())>100)throw std::invalid_argument("ITEM_WAYPOINTS_INVALID");
  }
 }
 if(item.contains("bendPoints")){
  const auto& points=item["bendPoints"];const int count=item.value("bendPointCount",1);
  if(!points.is_array()||count<1||count>32||points.size()!=static_cast<std::size_t>(count))throw std::invalid_argument("ITEM_BEND_INVALID");
  for(const auto& point:points)if(!point.is_object()||!point.contains("x")||!point["x"].is_number()||!point.contains("y")||!point["y"].is_number())throw std::invalid_argument("ITEM_BEND_INVALID");
 }
 if(item.value("kind","")=="stroke"){
  if(!item.contains("points")||!item["points"].is_array()||item["points"].size()>100000)throw std::invalid_argument("ITEM_STROKE_INVALID");
  for(const auto& point:item["points"])if(!point.is_object()||!point.contains("x")||!point["x"].is_number()||!point.contains("y")||!point["y"].is_number())throw std::invalid_argument("ITEM_STROKE_INVALID");
 }
}
inline Mutation prepare(const Json& operations,const std::function<std::optional<Json>(const std::string&)>& read,
 const std::unordered_set<std::string>& groups,bool admin,const std::unordered_set<std::string>* readable=nullptr,const std::unordered_set<std::string>* executable=nullptr,const std::unordered_set<std::string>* memberships=nullptr,
 const std::unordered_set<std::string>* creators=nullptr,const std::unordered_set<std::string>* deleters=nullptr){
 if(!operations.is_array()||operations.empty()||operations.size()>512)throw std::invalid_argument("QUERY_BATCH_INVALID");
 Mutation result;
 auto get=[&](const std::string& id)->Json{
  if(!validQueryItemId(id))throw std::invalid_argument("ITEM_ID_INVALID");
  if(result.items.contains(id))return result.items[id];
  const auto loaded=read(id);Json old=loaded.value_or(Json());
  if(!old.is_null()&&!queryCanAccess(old,readable?*readable:groups,admin))throw std::invalid_argument("ITEM_ACCESS_DENIED");
  result.previous[id]=old;result.expected[id]=old.is_null()?-1:old.value("__broker_revision",0LL);
  if(!old.is_null()&&old.value("kind","")=="host-tombstone")old=nullptr;
  if(!old.is_null()){old.erase("__host_version");old.erase("__broker_revision");old.erase("aiGenerated");}
  result.items[id]=old;return old;
 };
 for(const auto& operation:operations){
  if(!operation.is_object())throw std::invalid_argument("QUERY_ACTION_INVALID");
  const auto action=operation.value("action","");
  if(action=="translate"){
   const auto ids=operation.value("ids",Json::array());
   if(!ids.is_array()||ids.empty()||ids.size()>10000||!operation.contains("dx")||!operation["dx"].is_number()||!operation.contains("dy")||!operation["dy"].is_number())throw std::invalid_argument("ITEM_TRANSLATION_INVALID");
   const double dx=operation["dx"].get<double>(),dy=operation["dy"].get<double>();
   if(!std::isfinite(dx)||!std::isfinite(dy))throw std::invalid_argument("ITEM_TRANSLATION_INVALID");
   if(operation.contains("start")||operation.contains("end")){
    for(const auto* endpoint:{"start","end"})if(!operation.contains(endpoint)||!operation[endpoint].is_object()||operation[endpoint].size()!=2||!operation[endpoint].contains("x")||!operation[endpoint].contains("y")||!operation[endpoint]["x"].is_number()||!operation[endpoint]["y"].is_number()||!std::isfinite(operation[endpoint]["x"].get<double>())||!std::isfinite(operation[endpoint]["y"].get<double>()))throw std::invalid_argument("ITEM_TRANSLATION_INVALID");
    if(std::abs(operation["end"]["x"].get<double>()-operation["start"]["x"].get<double>()-dx)>1e-7||std::abs(operation["end"]["y"].get<double>()-operation["start"]["y"].get<double>()-dy)>1e-7)throw std::invalid_argument("ITEM_TRANSLATION_INVALID");
   }
   std::unordered_set<std::string> unique;
   for(const auto& value:ids){
    if(!value.is_string()||!unique.insert(value.get<std::string>()).second)throw std::invalid_argument("ITEM_TRANSLATION_INVALID");
    const auto id=value.get<std::string>();auto item=get(id);
    if(item.is_null()||item.value("kind","")=="connector"||item.value("type","")=="chat_room")throw std::invalid_argument("ITEM_NOT_FOUND");
    if(!queryCanAccess(item,groups,admin))throw std::invalid_argument("ITEM_WRITE_DENIED");
    if(queryObjectLocked(item))throw std::invalid_argument("ITEM_LOCKED");
    if(item.value("kind","")=="stroke")for(auto& point:item["points"]){point["x"]=point["x"].get<double>()+dx;point["y"]=point["y"].get<double>()+dy;}
    else{item["x"]=item.value("x",0.0)+dx;item["y"]=item.value("y",0.0)+dy;}
    validate(item);result.items[id]=item;
   }
   Json translated={{"ids",ids},{"dx",dx},{"dy",dy}};if(operation.contains("start")){translated["start"]=operation["start"];translated["end"]=operation["end"];}result.translations.push_back(translated);
  }else{
   result.only_translations=false;const auto id=operation.value("id","");auto old=get(id);
   if(operation.contains("expected_revision")&&(!operation["expected_revision"].is_number_integer()||old.is_null()||operation["expected_revision"]!=result.expected[id]))throw std::invalid_argument("CANVAS_WRITE_CONFLICT");
   if(action=="delete"){
    if(!old.is_null()&&old.value("kind","")=="project"&&old.value("projectType","")=="board"&&!admin)throw std::invalid_argument("PROJECT_MANAGE_DENIED");
    if(!old.is_null()&&!queryCanAccess(old,deleters?*deleters:groups,admin))throw std::invalid_argument("ITEM_WRITE_DENIED");
    if(queryObjectLocked(old))throw std::invalid_argument("ITEM_LOCKED");
    if(!old.is_null()&&old.value("type","")=="chat_room")throw std::invalid_argument("CHAT_QUERY_REQUIRED");
    result.items[id]=nullptr;continue;
   }
   if(action!="create"&&action!="patch")throw std::invalid_argument("QUERY_ACTION_INVALID");
   if(action=="create"&&!old.is_null())throw std::invalid_argument("ITEM_ALREADY_EXISTS");
   if(action=="patch"&&old.is_null())throw std::invalid_argument("ITEM_NOT_FOUND");
   const auto patch=operation.value("patch",Json::object()),unset=operation.value("unset",Json::array());
   if(!patch.is_object()||!unset.is_array())throw std::invalid_argument("ITEM_PATCH_INVALID");
   auto item=old.is_null()?Json::object():old;item.update(patch);
   if(operation.contains("notebook_structure")){
    const auto& structure=operation["notebook_structure"];
    if(action!="patch"||old.value("runtimeRole",std::string())!="notebook"||!old.contains("notebookCells")||patch.contains("notebookCells")||!structure.is_object()||structure.size()!=3||!structure.contains("order")||!structure["order"].is_array()||!structure.contains("insert")||!structure["insert"].is_array()||!structure.contains("remove")||!structure["remove"].is_array()||structure["order"].size()>32||structure["insert"].size()>32||structure["remove"].size()>32)throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");
    std::map<std::string,Json> cells;for(const auto& cell:item["notebookCells"])cells[cell["id"].get<std::string>()]=cell;
    for(const auto& id:structure["remove"]){if(!id.is_string())throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");const auto key=id.get<std::string>();cells.erase(key);if(item.contains("notebookResults"))item["notebookResults"].erase(key);}
    for(const auto& cell:structure["insert"]){if(!cell.is_object()||!cell.contains("id")||!cell["id"].is_string()||cells.count(cell["id"].get<std::string>()))throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");cells[cell["id"].get<std::string>()]=cell;}
    Json ordered=Json::array();std::unordered_set<std::string> seen;
    for(const auto& id:structure["order"]){if(!id.is_string()||!seen.insert(id.get<std::string>()).second)throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");auto found=cells.find(id.get<std::string>());if(found!=cells.end()){ordered.push_back(found->second);cells.erase(found);}}
    for(const auto& entry:cells)ordered.push_back(entry.second);item["notebookCells"]=ordered;
   }
   if(operation.contains("notebook_results")){
    const auto& results=operation["notebook_results"];
    if(action!="patch"||old.value("runtimeRole",std::string())!="notebook"||patch.contains("notebookResults")||!results.is_object()||results.size()!=2||!results.contains("set")||!results["set"].is_object()||!results.contains("remove")||!results["remove"].is_array()||results["set"].size()>32||results["remove"].size()>32)throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");
    if(!item.contains("notebookResults"))item["notebookResults"]=Json::object();
    item["notebookResults"].update(results["set"]);for(const auto& id:results["remove"]){if(!id.is_string())throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");item["notebookResults"].erase(id.get<std::string>());}
   }
   if(operation.contains("notebook_edits")){
    const auto& edits=operation["notebook_edits"];
    if(action!="patch"||old.value("runtimeRole",std::string())!="notebook"||!old.contains("notebookCells")||patch.contains("notebookCells")||!edits.is_array()||edits.size()>32)throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");
    std::unordered_set<std::string> edited;
    for(const auto& edit:edits){
     if(!edit.is_object()||(edit.size()!=2&&edit.size()!=3)||!edit.contains("id")||!edit["id"].is_string()||!edit.contains("patch")||!edit["patch"].is_object())throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");
     const auto cell_id=edit["id"].get<std::string>();if(!edited.insert(cell_id).second)throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");
     bool found=false;
     for(auto& cell:item["notebookCells"])if(cell.value("id",std::string())==cell_id){
      for(const auto& field:edit["patch"].items())if(field.key()!="source"&&field.key()!="cellType")throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");
      cell.update(edit["patch"]);if(edit.contains("source_delta")){if(edit["patch"].contains("source"))throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");cell["source"]=agora::textdelta::apply(cell.value("source",std::string()),edit["source_delta"]);}
      found=true;break;
     }
     if(!found)throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");
    }
   }
   if(operation.contains("text_edits")){
    const auto& edits=operation["text_edits"];
    if(action!="patch"||!edits.is_object()||edits.empty()||edits.size()>2)throw std::invalid_argument("ITEM_TEXT_DELTA_INVALID");
    for(const auto& field:edits.items()){
     if((field.key()!="text"&&field.key()!="code")||patch.contains(field.key())||!old.contains(field.key())||!old[field.key()].is_string())throw std::invalid_argument("ITEM_TEXT_DELTA_INVALID");
     item[field.key()]=agora::textdelta::apply(old[field.key()].get<std::string>(),field.value());
    }
   }
   if(operation.contains("points_append")){
    // A stroke being drawn is saved ~30 times a second. Instead of the whole point
    // list, the client sends the points after the prefix the server already has.
    // `last` pins that prefix; a mismatch is a conflict the client rebases.
    const auto& append=operation["points_append"];
    if(action!="patch"||old.value("kind","")!="stroke"||patch.contains("points")||!append.is_object()||append.size()!=3
     ||!append.contains("from")||!append["from"].is_number_integer()||append["from"].get<long long>()<0||!append.contains("last")||!append["last"].is_object()
     ||!append.contains("points")||!append["points"].is_array()||!old.contains("points")||!old["points"].is_array())
     throw std::invalid_argument("ITEM_POINTS_DELTA_INVALID");
    const auto from=static_cast<std::size_t>(append["from"].get<long long>());
    const auto& base=old["points"];
    const auto same_number=[](const Json& a,const Json& b){return a.is_number()&&b.is_number()&&a.get<double>()==b.get<double>();};
    const auto same_point=[&](const Json& a,const Json& b){
     if(!a.is_object()||!b.is_object()||!a.contains("x")||!a.contains("y")||!b.contains("x")||!b.contains("y")||!same_number(a["x"],b["x"])||!same_number(a["y"],b["y"]))return false;
     return a.contains("pressure")==b.contains("pressure")&&(!a.contains("pressure")||same_number(a["pressure"],b["pressure"]));
    };
    if(from==0||from>base.size()||!same_point(base[from-1],append["last"]))throw std::invalid_argument("CANVAS_TEXT_CONFLICT");
    Json points=Json::array();
    for(std::size_t i=0;i<from;i++)points.push_back(base[i]);
    for(const auto& point:append["points"])points.push_back(point);
    item["points"]=std::move(points);
   }
   if(old.is_null()&&!item.contains("permission"))item["permission"]=memberships?*memberships:readable?*readable:groups;
   for(const auto& field:unset){if(!field.is_string()||field.get<std::string>().rfind("__",0)==0)throw std::invalid_argument("ITEM_PATCH_INVALID");item.erase(field.get<std::string>());}
   if(!old.is_null()&&old.value("kind","")!=item.value("kind",""))throw std::invalid_argument("ITEM_KIND_INVALID");
   const bool output_only=action=="patch"&&old.is_object()&&old.value("runtimeRole","")=="output"&&patch.size()==1&&patch.contains("runtimeResults")&&unset.empty();
   const bool state_only=!operation.contains("notebook_edits")&&action=="patch"&&old.is_object()&&agora::shared::runtimeTarget(old)&&patch.size()==1&&patch.contains("runtimeState")&&unset.empty();
   // Members who may execute mirror what the canvas VM or cluster reports into container, network and Kubernetes objects.
   const bool vm_state_only=!operation.contains("notebook_edits")&&!operation.contains("text_edits")&&action=="patch"&&old.is_object()&&containerRole(old.value("runtimeRole",std::string()))&&patch.size()+unset.size()==1&&
    [&]{for(const char* field:{"containerState","imageState","networkState","kubeState"})if(patch.contains(field)||(unset.size()==1&&unset[0]==field))return true;return false;}();
   const bool notebook_only=!operation.contains("notebook_edits")&&action=="patch"&&old.is_object()&&old.value("runtimeRole","")=="notebook"&&patch.size()==1&&patch.contains("notebookResults")&&unset.empty();
   const bool notebook_cell_result_only=action=="patch"&&old.is_object()&&old.value("runtimeRole","")=="notebook-cell"&&patch.size()==1&&patch.contains("notebookResult")&&unset.empty();
   const bool result_delta_only=action=="patch"&&old.is_object()&&old.value("runtimeRole",std::string())=="notebook"&&operation.contains("notebook_results")&&patch.empty()&&unset.empty();
   const bool execution_only=!operation.contains("notebook_structure")&&!operation.contains("text_edits")&&!operation.contains("notebook_edits")&&(output_only||state_only||vm_state_only||notebook_only||notebook_cell_result_only||result_delta_only);
   const auto& writers=execution_only&&executable?*executable:action=="create"&&creators?*creators:groups;
   if(!old.is_null()&&!queryCanAccess(old,writers,admin))throw std::invalid_argument("ITEM_WRITE_DENIED");
   agora::question::validateRevision(old,item);validate(item);bool project_manager=false;
   if(item.value("kind","")=="project"){
    const auto board_id=item.value("projectBoard",std::string());
    const auto board=item.value("projectType","")=="board"?old:(result.items.contains(board_id)?result.items[board_id]:read(board_id).value_or(Json()));
    project_manager=board.is_object()&&board.value("kind","")=="project"&&board.value("projectType","")=="board"&&queryCanAccess(board,writers,admin);
   }
   agora::project::authority(old,item,admin,project_manager);agora::presentation::stamp(old,item);item=queryUpdatedItem(old,item,writers,admin,memberships?memberships:readable,execution_only);
   const auto kind=item.value("kind","");
   if(!old.is_null()&&(kind=="text"||kind=="note"||kind=="code")&&item.contains("automerge_snapshot")){
    if(old.contains("automerge_snapshot"))item["automerge_snapshot"]=old["automerge_snapshot"];
    Json merged=Json::array();std::unordered_set<std::string> seen;
    for(const auto& source:{old.value("automerge_changes",Json::array()),item.value("automerge_changes",Json::array())})for(const auto& change:source)if(seen.insert(change["change"].get<std::string>()).second)merged.push_back(change);
    item["automerge_changes"]=std::move(merged);
   }
   result.items[id]=item;
  }
  if(result.items.size()>20000)throw std::invalid_argument("QUERY_BATCH_INVALID");
 }
 // Resolve connector endpoints after all mutations, so a batch can create its graph.
 for(const auto& entry:result.items.items())if(!entry.value().is_null()&&entry.value().value("kind","")=="connector"){
  const auto from=entry.value().value("from",""),to=entry.value().value("to","");
  if(from==to||!validQueryItemId(from)||!validQueryItemId(to))throw std::invalid_argument("ITEM_CONNECTOR_INVALID");
  for(const auto& id:{from,to}){
   const auto endpoint=result.items.contains(id)?result.items[id]:read(id).value_or(Json());
   if(endpoint.is_null()||!queryCanAccess(endpoint,readable?*readable:groups,admin)||endpoint.value("kind","")=="connector"||endpoint.value("kind","")=="host-tombstone")throw std::invalid_argument("ITEM_CONNECTOR_INVALID");
  }
 }
 for(const auto& entry:result.items.items())if(!entry.value().is_null()&&entry.value().value("kind","")=="project"){
  auto lookup=[&](const std::string& key)->Json{if(!validQueryItemId(key))throw std::invalid_argument("PROJECT_REFERENCE_INVALID");auto value=result.items.contains(key)?result.items[key]:read(key).value_or(Json());if(!value.is_null()&&!queryCanAccess(value,readable?*readable:groups,admin))throw std::invalid_argument("PROJECT_REFERENCE_ACCESS_DENIED");return value;};
  const auto old=result.previous.value(entry.key(),Json());agora::project::links(entry.key(),entry.value(),old,lookup,admin);
 }
 auto final_item=[&](const std::string& key)->Json{if(result.items.contains(key))return result.items[key];return read(key).value_or(Json());};
 for(const auto& entry:result.items.items())if(!entry.value().is_null()){
  const auto& value=entry.value();
  if(value.value("runtimeRole","")=="notebook"){
   const auto old=result.previous.value(entry.key(),Json());
   const auto old_ids=old.is_object()?old.value("notebookCellIds",Json::array()):Json::array();
   const auto new_ids=value.value("notebookCellIds",Json::array());
   const bool access_changed=old.is_null()||old.value("permission",Json())!=value.value("permission",Json())||old.value("groupId",Json())!=value.value("groupId",Json());
   if(old.is_null()||old_ids!=new_ids||access_changed){
    for(const auto& child_id:new_ids){
     const auto child=final_item(child_id.get<std::string>());
     if(child.is_null()||child.value("runtimeRole","")!="notebook-cell"||child.value("notebookId","")!=entry.key()||child.value("permission",Json())!=value.value("permission",Json())||child.value("groupId",Json())!=value.value("groupId",Json())||!queryCanAccess(child,readable?*readable:groups,admin))throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");
    }
    for(const auto& child_id:old_ids)if(std::find(new_ids.begin(),new_ids.end(),child_id)==new_ids.end()){
     const auto child=final_item(child_id.get<std::string>());
     if(!child.is_null()&&child.value("runtimeRole","")=="notebook-cell"&&child.value("notebookId","")==entry.key())throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");
    }
   }
  }
  if(value.value("runtimeRole","")=="notebook-cell"){
   const auto old=result.previous.value(entry.key(),Json());
   if(old.is_null()||old.value("notebookId","")!=value.value("notebookId","")||old.value("permission",Json())!=value.value("permission",Json())||old.value("groupId",Json())!=value.value("groupId",Json())){
    const auto parent_id=value.value("notebookId","");const auto parent=final_item(parent_id);
    if(parent.is_null()||parent.value("runtimeRole","")!="notebook")throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");
    const auto ids=parent.value("notebookCellIds",Json::array());
    if(std::find(ids.begin(),ids.end(),entry.key())==ids.end()||value.value("permission",Json())!=parent.value("permission",Json())||value.value("groupId",Json())!=parent.value("groupId",Json()))throw std::invalid_argument("ITEM_NOTEBOOK_INVALID");
   }
  }
 }
 std::unordered_map<std::string,Json> frameReferences;
 for(const auto& entry:result.items.items())if(!entry.value().is_null()){
  const auto& value=entry.value();std::string frame;
  if(value.contains("frameId"))frame=value["frameId"].get<std::string>();
  if(value.value("kind","")=="portfolio"&&value.contains("portfolioCursor"))frame=value["portfolioCursor"]["frameId"].get<std::string>();
  if(!frame.empty()){if(!validQueryItemId(frame))throw std::invalid_argument("ITEM_PRESENTATION_INVALID");if(!result.items.contains(frame)&&!frameReferences.count(frame))frameReferences[frame]=read(frame).value_or(Json());auto target=result.items.contains(frame)?result.items[frame]:frameReferences.at(frame);if(target.is_null()||target.value("kind","")!="frame"||!queryCanAccess(target,readable?*readable:groups,admin))throw std::invalid_argument("FRAME_ACCESS_DENIED");}
 }
 if(result.items.dump().size()>8*1024*1024)throw std::invalid_argument("QUERY_BATCH_TOO_LARGE");
 return result;
}
}
