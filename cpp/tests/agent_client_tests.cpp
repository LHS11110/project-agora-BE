#include "service/AgentClient.hpp"
#include "service/RuntimeKernelClient.hpp"
#include "service/CanvasAgentTools.hpp"
#include "service/CanvasAgentSessions.hpp"
#include "TestSupport.hpp"
#include <thread>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <cstring>
#include <cstdlib>
using Json=nlohmann::json;
void bridgeRoundTrip(){
 char directory[]="/tmp/agora-agent-test-XXXXXX";AGORA_CHECK(mkdtemp(directory));
 const std::string path=std::string(directory)+"/agent.sock";setenv("AGORA_AGENT_SOCKET",path.c_str(),1);
 int server=socket(AF_UNIX,SOCK_STREAM,0);sockaddr_un address{};address.sun_family=AF_UNIX;std::strcpy(address.sun_path,path.c_str());
 AGORA_CHECK(bind(server,reinterpret_cast<sockaddr*>(&address),sizeof(address))==0);AGORA_CHECK(listen(server,1)==0);
 std::thread worker([&]{int fd=accept(server,nullptr,nullptr);FILE* io=fdopen(fd,"r+");char* line=nullptr;size_t size=0;
  getline(&line,&size,io);
  const std::string frames="{\"type\":\"output\",\"output\":\"reading\"}\n{\"type\":\"tool\",\"id\":1,\"name\":\"get_objects\",\"arguments\":{\"ids\":[\"a\"]}}\n";
  fwrite(frames.data(),1,frames.size(),io);fflush(io);getline(&line,&size,io);
  const auto result=Json::parse(line);const std::string final=Json{{"answer",result["result"]["text"]}}.dump()+"\n";fwrite(final.data(),1,final.size(),io);fflush(io);
  free(line);fclose(io);
 });
 std::string progress;auto result=agora::agent::request({{"message","hi"}},[](const std::string& name,const Json& args){AGORA_CHECK(name=="get_objects"&&args["ids"][0]=="a");return Json{{"text","done"}};},[&](const std::string& text){progress+=text;});
 worker.join();close(server);unlink(path.c_str());rmdir(directory);
 AGORA_CHECK(result["answer"]=="done"&&progress=="reading");
 auto unavailable=agora::agent::request(Json::object(),{},{});AGORA_CHECK(unavailable["error"]=="AGENT_UNAVAILABLE");
 Json session{{"status","complete"},{"owner_id",1},{"visibility",Json::array({Json::array({"a"}),Json::array({"b"})})}};
 AGORA_CHECK(!agora::agent::sessionVisible(session,2,{"a"},false));
 AGORA_CHECK(agora::agent::sessionVisible(session,2,{"a","b"},false));
 AGORA_CHECK(agora::agent::sessionVisible(session,2,{},true));
 session["status"]="draft";AGORA_CHECK(!agora::agent::sessionVisible(session,2,{"a","b"},true));
 AGORA_CHECK(agora::agent::sessionVisible(session,1,{"a","b"},false));
 AGORA_CHECK(!agora::agent::publicSession(session,2).contains("visibility"));
 agora::agent::options({{"reasoning_effort","high"},{"max_steps",3},{"max_tokens",4096}});
 for(const auto& invalid:Json::array({Json{{"max_steps",1.5}},Json{{"api_key","forged"}},Json{{"reasoning_effort","medium"}},Json{{"top_p",false}}})){
  bool rejected=false;try{agora::agent::options(invalid);}catch(const std::invalid_argument&){rejected=true;}AGORA_CHECK(rejected);
 }
 const Json image{{"name","chart.jpg"},{"media_type","image/jpeg"},{"data","QUJDRA=="}};
 AGORA_CHECK(agora::agent::images(Json::object(),"run").empty());
 AGORA_CHECK(agora::agent::images(Json{{"images",Json::array({image,image})}},"run").size()==2);
 for(const auto& invalid:Json::array({
   Json{{"images",Json::array({image,image,image,image,image})}},
   Json{{"images","QUJD"}},
   Json{{"images",Json::array({Json{{"name","a"},{"media_type","image/svg+xml"},{"data","QUJD"}}})}},
   Json{{"images",Json::array({Json{{"name","a"},{"media_type","image/png"},{"data","QU=D"}}})}},
   Json{{"images",Json::array({Json{{"name","a"},{"media_type","image/png"},{"data","QUJ"}}})}},
   Json{{"images",Json::array({Json{{"name",""},{"media_type","image/png"},{"data","QUJD"}}})}},
   Json{{"images",Json::array({Json{{"name","a"},{"media_type","image/png"},{"data","QUJD"},{"url","x"}}})}},
   Json{{"images",Json::array({Json{{"name","a"},{"media_type","image/png"},{"data",std::string(600004,'A')}}})}}})){
  bool rejected=false;try{agora::agent::images(invalid,"run");}catch(const std::invalid_argument&){rejected=true;}AGORA_CHECK(rejected);
 }
 {bool rejected=false;try{agora::agent::images(Json{{"images",Json::array({image})}},"status");}catch(const std::invalid_argument&){rejected=true;}AGORA_CHECK(rejected);}
 {Json big{{"name","a"},{"media_type","image/png"},{"data",std::string(400000,'A')}};
  bool rejected=false;try{agora::agent::images(Json{{"images",Json::array({big,big})}},"run");}catch(const std::invalid_argument&){rejected=true;}AGORA_CHECK(rejected);}
 const auto selected=Json::array({"chosen"});
 const auto request=Json{{"confirmed_delete_id","chosen"}};
 AGORA_CHECK(agora::agent::confirmedDeleteId(Json::object(),selected,"run").empty());
 AGORA_CHECK(agora::agent::confirmedDeleteId(request,selected,"run")=="chosen");
 for(const auto& selection:{Json::array(),Json::array({"other"}),Json::array({"chosen","other"})}){
  bool rejected=false;
  try{agora::agent::confirmedDeleteId(request,selection,"run");}
  catch(const std::invalid_argument& e){rejected=std::string(e.what())=="AGENT_DELETE_DISABLED";}
  AGORA_CHECK(rejected);
 }
 const auto chosen=Json{{"id","chosen"},{"revision",8}};
 const auto other=Json{{"id","other"},{"revision",8}};
 const auto args=Json{{"objects",Json::array({chosen})}};
 AGORA_CHECK(agora::agent::matchesConfirmedDelete(chosen,args));
 AGORA_CHECK(!agora::agent::matchesConfirmedDelete(Json(),args));
 AGORA_CHECK(!agora::agent::matchesConfirmedDelete(other,args));
 AGORA_CHECK(!agora::agent::matchesConfirmedDelete(chosen,Json{{"objects",Json::array({chosen,other})}}));
 AGORA_CHECK(!agora::agent::matchesConfirmedDelete(Json{{"id","chosen"},{"revision",9}},args));
 const Json editRequest{{"confirmed_edit_id","chosen"}};
 AGORA_CHECK(agora::agent::confirmedEditId(editRequest,selected,"run")=="chosen");
 const auto changes=Json{{"changes",Json::array({{{"id","chosen"},{"revision",8},{"patch",{{"title","updated"}}}}})}};
 agora::agent::requireMutationScope(true,"patch_objects",changes,"chosen");
 agora::agent::requireMutationScope(false,"patch_objects",changes,"");
 auto rejectsMutation=[&](bool isPublic,const std::string& name,const Json& toolArgs,const std::string& id){
  try{agora::agent::requireMutationScope(isPublic,name,toolArgs,id);}
  catch(const std::invalid_argument&){return true;}
  return false;
 };
 AGORA_CHECK(rejectsMutation(true,"patch_objects",changes,""));
 AGORA_CHECK(rejectsMutation(true,"patch_objects",changes,"other"));
 auto extraChanges=changes;extraChanges["changes"].push_back(other);
 AGORA_CHECK(rejectsMutation(true,"patch_objects",extraChanges,"chosen"));
 AGORA_CHECK(rejectsMutation(true,"create_objects",Json::object(),"chosen"));
 AGORA_CHECK(rejectsMutation(true,"delete_objects",args,"chosen"));
 AGORA_CHECK(rejectsMutation(false,"patch_objects",changes,"other"));
 auto item=Json{{"kind","text"},{"renderMode","code"},{"text","print(1)"},{"x",.1},{"width",.4}};agora::agent::fields(item);
 item["permission"]="admin-group";bool denied=false;try{agora::agent::fields(item);}catch(const std::invalid_argument&){denied=true;}AGORA_CHECK(denied);
 auto publicItem=agora::agent::publicItem({{"kind","text"},{"text","source"},{"token","hidden"},{"runtimeResults",Json::array()}},true);AGORA_CHECK(publicItem["text"]=="source"&&!publicItem.contains("token")&&!publicItem.contains("runtimeResults"));

 // MCP writes snap geometry, including negative ties and subpixel sizes.
 auto geometry=Json{{"x",.1234},{"y",-.2345},{"width",.0001},{"height",.1801}};
 agora::agent::snapGeometry(geometry);
 AGORA_CHECK((geometry==Json{{"x",197.0/1600},{"y",-.234},{"width",1.0/1600},{"height",.18}}));
 auto partial=Json{{"y",.2345},{"text","unchanged"}};
 agora::agent::snapGeometry(partial);
 AGORA_CHECK((partial==Json{{"y",.235},{"text","unchanged"}}));
 for(auto invalid: {Json{{"x","1"}},Json{{"height",0}},Json{{"width",-.1}}}){
  bool rejected=false;
  try{agora::agent::snapGeometry(invalid);}catch(const std::invalid_argument&){rejected=true;}
  AGORA_CHECK(rejected);
 }

 // Agent options: API engine only; VM CLI agent options are rejected.
 agora::agent::options({{"engine","api"},{"reasoning_effort","low"},{"max_steps",6},{"locale","en"}});
 // Other providers' APIs: a provider id from the fixed list and a model name.
 agora::agent::options({{"engine","api"},{"provider","anthropic"},{"model","claude-opus-5-5"},{"reasoning_effort","high"},{"max_tokens",8192},{"max_steps",6},{"temperature",1},{"top_p",.95},{"locale","ko"}});
 agora::agent::options({{"provider","openrouter"},{"model","openrouter/auto"}});
 agora::agent::options({{"provider","gemini"},{"model",""}});
 for(const auto& bad:Json::array({
     Json{{"provider","custom"}},
     Json{{"provider","exaone"}},
     Json{{"provider",1}},
     Json{{"base_url","https://example.com"}},
     Json{{"model","../x"}},
     Json{{"model","gpt 5"}},
     Json{{"model",std::string(129,'a')}},
     Json{{"engine","cli"}},
     Json{{"engine","local"}},
     Json{{"cli_tool","claude"}},
     Json{{"cli_command","agora-canvas list"}},
     Json{{"cli_model","x"}},
     Json{{"locale","de"}},
 })){
  bool rejected=false;try{agora::agent::options(bad);}catch(const std::invalid_argument&){rejected=true;}AGORA_CHECK(rejected);
 }

 // RuntimeKernelClient::requestWithTools bidirectional round-trip
 {
  char dir2[]="/tmp/agora-kernel-tool-test-XXXXXX";AGORA_CHECK(mkdtemp(dir2));
  const std::string kpath=std::string(dir2)+"/mgr.sock";
  int ksrv=socket(AF_UNIX,SOCK_STREAM,0);sockaddr_un kaddr{};kaddr.sun_family=AF_UNIX;std::strcpy(kaddr.sun_path,kpath.c_str());
  AGORA_CHECK(bind(ksrv,reinterpret_cast<sockaddr*>(&kaddr),sizeof(kaddr))==0);AGORA_CHECK(listen(ksrv,1)==0);
  std::thread kworker([&]{
   int fd=accept(ksrv,nullptr,nullptr);FILE* io=fdopen(fd,"r+");char* line=nullptr;size_t size=0;
   getline(&line,&size,io);
   const auto req=Json::parse(line);AGORA_CHECK(req["action"]=="tool_stream");
   const std::string frames="{\"type\":\"output\",\"output\":\"starting\"}\n{\"type\":\"tool\",\"id\":7,\"name\":\"list_objects\",\"arguments\":{\"offset\":0}}\n";
   fwrite(frames.data(),1,frames.size(),io);fflush(io);
   getline(&line,&size,io);
   const auto tr=Json::parse(line);AGORA_CHECK(tr["type"]=="tool_result"&&tr["id"]==7&&tr["result"]["objects"][0]=="o1");
   const std::string done=Json{{"answer","done"}}.dump()+"\n";
   fwrite(done.data(),1,done.size(),io);fflush(io);
   free(line);fclose(io);
  });
  std::string kprog;
  auto kresult=RuntimeKernelClient(kpath).requestWithTools(
      {{"canvasId",1},{"action","tool_stream"}},
      [](const std::string& name,const Json& args){
       AGORA_CHECK(name=="list_objects"&&args["offset"]==0);
       return Json{{"objects",Json::array({"o1"})}};
      },
      [&](const std::string& text){kprog+=text;});
  kworker.join();close(ksrv);unlink(kpath.c_str());rmdir(dir2);
  AGORA_CHECK(kresult["answer"]=="done"&&kprog=="starting");
 }
}
int main(){return runTest("agent Unix bridge, tool validation and source filtering",bridgeRoundTrip);}
