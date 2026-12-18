#include "service/CanvasBrokerOperations.hpp"
#include "service/RuntimeEnvironment.hpp"
#include "TestSupport.hpp"
using Json=nlohmann::json;
void presentation(){Json config={{"effect","float"},{"duration",1000},{"delay",0},{"loop",false},{"easing","ease"},{"distance",40}},item={{"kind","shape"},{"shapeType","rectangle"},{"x",0},{"y",0},{"width",.2},{"height",.2},{"permission","writers"},{"animation",config},{"animationPlayback",{{"runId","one"},{"action","play"},{"startedAt",0},{"config",config}}}};auto r=agora::broker::prepare(Json::array({{{"action","create"},{"id","shape"},{"patch",item}}}),[](const std::string&)->std::optional<Json>{return std::nullopt;},{"writers"},false);AGORA_CHECK(r.items["shape"]["animationPlayback"]["startedAt"].get<long long>()>1000000000000LL);item["animation"]["duration"]=-1;bool rejected=false;try{agora::broker::validate(item);}catch(const std::invalid_argument&){rejected=true;}AGORA_CHECK(rejected);Json p={{"kind","portfolio"},{"title","Portfolio"},{"portfolioDescription",""},{"portfolioPages",Json::array({{{"id","scene"},{"title","Project"},{"notes","Overview"},{"objectIds",Json::array({"shape"})}}})}};agora::broker::validate(p);p["portfolioPages"][0]["objectIds"].push_back("shape");rejected=false;try{agora::broker::validate(p);}catch(const std::invalid_argument&){rejected=true;}AGORA_CHECK(rejected);}
void frames(){
 Json f={{"kind","frame"},{"title","Frame"},{"text",""},{"frameOrder",0},{"rotation",0},{"x",0},{"y",0},{"width",.8},{"height",.72},{"permission","writers"}};
 Json config={{"effect","fade"},{"duration",1000},{"delay",0},{"loop",false},{"easing","ease"},{"distance",40}};
 Json a={{"kind","shape"},{"shapeType","rectangle"},{"x",.1},{"y",.1},{"width",.2},{"height",.1},{"permission","writers"},{"frameId","f"},{"animationPriority",0},{"animation",config}};
 std::map<std::string,Json> store;auto read=[&](const std::string& id)->std::optional<Json>{return store.count(id)?std::optional<Json>(store[id]):std::nullopt;};
 auto run=[&](Json operations){auto m=agora::broker::prepare(operations,read,{"writers"},false);for(const auto& e:m.items.items())store[e.key()]=e.value();return m;};
 run(Json::array({{{"action","create"},{"id","f"},{"patch",f}},{{"action","create"},{"id","a"},{"patch",a}}}));
 Json p={{"kind","portfolio"},{"title","P"},{"portfolioDescription",""},{"portfolioPages",Json::array()},{"permission","writers"},{"portfolioCursor",{{"runId","first"},{"previousRunId",""},{"frameId","f"},{"step",0},{"startedAt",0}}}};
 auto created=run(Json::array({{{"action","create"},{"id","p"},{"patch",p}}}));AGORA_CHECK(created.items["p"]["portfolioCursor"]["startedAt"].get<long long>()>1000000000000LL);
 auto cursor=p["portfolioCursor"];cursor["runId"]="second";cursor["step"]=1;
 bool stale=false;try{run(Json::array({{{"action","patch"},{"id","p"},{"patch",{{"portfolioCursor",cursor}}}}}));}catch(const std::invalid_argument& e){stale=std::string(e.what())=="PRESENTATION_STEP_STALE";}AGORA_CHECK(stale);
 cursor["previousRunId"]="first";run(Json::array({{{"action","patch"},{"id","p"},{"patch",{{"portfolioCursor",cursor}}}}}));
 a["frameId"]="missing";bool denied=false;try{run(Json::array({{{"action","patch"},{"id","a"},{"patch",a}}}));}catch(const std::invalid_argument& e){denied=std::string(e.what())=="FRAME_ACCESS_DENIED";}AGORA_CHECK(denied);
 a["frameId"]="f";a["animationPriority"]=-1;denied=false;try{agora::broker::validate(a);}catch(const std::invalid_argument&){denied=true;}AGORA_CHECK(denied);
 for(const Json& roles:{Json::array(),Json::array({"containers"}),Json::array({"presentation","containers","objects"}),Json::array({"build"}),Json::array({"env"})}){auto framed=f;framed["frameRoles"]=roles;agora::broker::validate(framed);}
 run(Json::array({{{"action","patch"},{"id","f"},{"patch",{{"frameRoles",Json::array({"containers","objects"})}}}}}));AGORA_CHECK(store["f"]["frameRoles"].size()==2);
 for(const Json& roles:{Json("containers"),Json(nullptr),Json::array({"root"}),Json::array({1}),Json::array({"objects","objects"})}){auto framed=f;framed["frameRoles"]=roles;denied=false;try{agora::broker::validate(framed);}catch(const std::invalid_argument&){denied=true;}AGORA_CHECK(denied);}
 // A frame that builds its code holds the image state, up to a compiler's messages; other fields stay with their objects.
 {auto built=f;built["frameRoles"]=Json::array({"build"});built["imageState"]={{"status","error"},{"error",std::string(6000,'x')}};agora::broker::validate(built);
 for(auto bad:{Json("ready"),Json{{"error",std::string(9000,'x')}}}){auto framed=built;framed["imageState"]=bad;denied=false;try{agora::broker::validate(framed);}catch(const std::invalid_argument&){denied=true;}AGORA_CHECK(denied);}
 auto framed=built;framed["containerState"]=Json::object();denied=false;try{agora::broker::validate(framed);}catch(const std::invalid_argument&){denied=true;}AGORA_CHECK(denied);}
 // Variables are the frame's, in either state of the function, and bounded.
 {auto env=f;env["frameEnv"]="API_URL=https://example.test\n# note";agora::broker::validate(env);env["frameRoles"]=Json::array({"env"});agora::broker::validate(env);
 run(Json::array({{{"action","patch"},{"id","f"},{"patch",{{"frameEnv","A=1"}}}}}));AGORA_CHECK(store["f"]["frameEnv"]=="A=1");
 for(auto bad:{Json(1),Json(nullptr),Json(std::string(80001,'x'))}){auto framed=env;framed["frameEnv"]=bad;denied=false;try{agora::broker::validate(framed);}catch(const std::invalid_argument&){denied=true;}AGORA_CHECK(denied);}
 auto shape=a;shape["animationPriority"]=0;shape["frameEnv"]="A=1";denied=false;try{agora::broker::validate(shape);}catch(const std::invalid_argument&){denied=true;}AGORA_CHECK(denied);}
 // What an execution may carry.
 {using agora::runtime::validEnvironment;AGORA_CHECK(validEnvironment(Json::object()));AGORA_CHECK(validEnvironment(Json{{"_a1","값 = x"}}));
 Json many=Json::object();for(int i=0;i<65;++i)many["A"+std::to_string(i)]="";
 for(const Json& bad:std::vector<Json>{Json("A=1"),Json::array(),Json{{"1A","x"}},Json{{"A-B","x"}},Json{{"","x"}},Json{{"A",1}},Json{{"A",std::string("x\0y",3)}},Json{{"A",std::string(16384,'x')}},many})AGORA_CHECK(!validEnvironment(bad));}
 a["animationPriority"]=0;a["frameRoles"]=Json::array({"containers"});denied=false;try{agora::broker::validate(a);}catch(const std::invalid_argument&){denied=true;}AGORA_CHECK(denied);
}

int main(){return runTest("portfolio schema, frames, priority groups, cursor sequencing and server-stamped playback",[]{presentation();frames();});}
