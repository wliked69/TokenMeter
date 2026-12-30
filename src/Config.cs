using System;
using System.Collections;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;

namespace TokenMeter
{
    using Map = Dictionary<string, object>;
    internal enum Api { Chat, Responses, Claude, Gemini }
    internal class Config
    {
        public Api Api;
        public string Base, Key, Model, Prompt;
        public int Count = 1, Parallel = 1, Limit = 512, Timeout = 120;
        public int LimitStyle; // auto, max_tokens, max_completion_tokens
        public bool IncludeUsage = true, Demo;
        public static readonly string[] Defaults = {
            "https://api.openai.com/v1", "https://api.openai.com/v1",
            "https://api.anthropic.com/v1", "https://generativelanguage.googleapis.com/v1beta"
        };
        public const string StandardPrompt = "请用中文写一篇约 1500 字的科普文章，介绍深海生物如何适应黑暗与高压。直接输出正文，不要列提纲。";
        static readonly string[] Suffixes = {"/chat/completions", "/responses", "/messages"};
        public static bool Google(Uri url) {
            return url.Scheme=="https" && url.IsDefaultPort && url.Host=="generativelanguage.googleapis.com";
        }
        // Only normalize Google's resource names on Google's own compatibility endpoint.
        // Relays can use models/ as a routing prefix.
        public static string ModelId(Api api, Uri url, string id) {
            if (id!=null && (api==Api.Gemini || (api==Api.Chat && Google(url))) && id.StartsWith("models/",StringComparison.Ordinal))
                return id.Substring(7);
            return id;
        }
        public static string Lowest(Api api, string id) {
            if (string.IsNullOrEmpty(id)) return "";
            id=id.Trim().ToLowerInvariant();
            if (api==Api.Chat || api==Api.Gemini) {
                string name=id.StartsWith("models/",StringComparison.Ordinal) ? id.Substring(7) : id;
                switch (name) {
                    case "gemini-4-hydrogen": case "gemini-4-neon": case "gemini-4-carbon":
                    case "gemini-3.8-flash": case "gemini-3.1-pro-preview": case "gemini-3-pro-preview":
                        return "low";
                    case "gemini-helium": case "gemini-3.6-flash": case "gemini-3.5-flash-lite":
                    case "gemini-3.1-flash-lite": case "gemini-3-flash-preview":
                        return "minimal";
                    case "gemini-2.5-flash": case "gemini-2.5-flash-lite": return "none";
                }
            }
            if (api!=Api.Chat && api!=Api.Responses) return "";
            switch (Regex.Replace(id,@"-\d{4}-\d{2}-\d{2}$","")) {
                case "gpt-5": case "gpt-5-mini": case "gpt-5-nano": return "minimal";
                case "gpt-5.1": case "gpt-5.2": case "gpt-5.4": case "gpt-5.4-mini": case "gpt-5.4-nano": case "gpt-5.5": return "none";
                case "gpt-6-astra": case "gpt-6.1-sol": case "gpt-6.2-astra": case "gpt-6.3-astra":
                case "o1": case "o3": case "o3-mini": case "o4-mini": return "low";
                default: return "";
            }
        }
        public string Effort {get {return Demo ? "" : Lowest(Api,Model);}}
        public Uri Address(bool list)
        {
            Uri origin;
            string value = (Base ?? "").Trim();
            if (!Uri.TryCreate(value, UriKind.Absolute, out origin) ||
                (origin.Scheme != Uri.UriSchemeHttp && origin.Scheme != Uri.UriSchemeHttps) ||
                !string.IsNullOrEmpty(origin.UserInfo) || !string.IsNullOrEmpty(origin.Fragment) ||
                (origin.Query.Length != 0 && !(Api == Api.Gemini && origin.Query == "?alt=sse")) ||
                value.Contains("\\") || value.Any(char.IsWhiteSpace))
                throw new ArgumentException("请填入 http:// 或 https:// 开头的接口地址，不要带密钥、空格或查询参数。");
            if (!string.IsNullOrEmpty(Key) && Key.Any(c => c < 33 || c > 126))
                throw new ArgumentException("API Key 含空格、换行或无效字符。请只粘贴密钥本身。");
            var path = origin.AbsolutePath.TrimEnd('/');
            for (int i = 0; i < Suffixes.Length; i++)
            {
                if (!path.EndsWith(Suffixes[i], StringComparison.OrdinalIgnoreCase)) continue;
                if ((int)Api != i) throw new ArgumentException("完整地址与接口类型不符，请修改接口类型或只填 Base URL。");
                path = path.Substring(0, path.Length - Suffixes[i].Length);
            }
            var gem = Regex.Match(path, @"/models/([^/]+):streamGenerateContent$", RegexOptions.IgnoreCase);
            if (gem.Success)
            {
                if (Api != Api.Gemini) throw new ArgumentException("请切换到 Gemini 接口。");
                if (!list && Uri.UnescapeDataString(gem.Groups[1].Value) != GeminiModel)
                    throw new ArgumentException("地址内的模型与输入的模型不一致。可只填到 /v1beta。");
                path = path.Substring(0, gem.Index);
            }
            if (Google(origin)) {
                if (Api==Api.Chat && (path=="" || path=="/v1beta")) path="/v1beta/openai";
                if (Api==Api.Gemini && path=="/v1beta/openai") path="/v1beta";
            }
            if (path.Length == 0) path = Api == Api.Gemini ? "/v1beta" : "/v1";
            string root = origin.GetLeftPart(UriPartial.Authority) + path;
            if (list) return new Uri(root + "/models");
            if (string.IsNullOrWhiteSpace(Model) || Model.Length > 256 || Model.Any(char.IsControl))
                throw new ArgumentException("请输入模型 ID，或点击「获取」选择模型。");
            if (string.IsNullOrWhiteSpace(ModelId(Api,origin,Model))) throw new ArgumentException("请填写完整的模型 ID。");
            if (string.IsNullOrWhiteSpace(Prompt)) throw new ArgumentException("请填写测试提示词。");
            if (Api == Api.Gemini)
            {
                if (!Regex.IsMatch(GeminiModel, @"^[A-Za-z0-9][A-Za-z0-9_.-]*$"))
                    throw new ArgumentException("Gemini 模型名格式不正确。");
                return new Uri(root + "/models/" + GeminiModel + ":streamGenerateContent?alt=sse");
            }
            return new Uri(root + Suffixes[(int)Api]);
        }
        public string GeminiModel { get {return Model.StartsWith("models/") ? Model.Substring(7) : Model;} }

        public string Body(Uri url)
        {
            var ser = Json.Create();
            string effort=Effort;
            if (Api == Api.Responses) {
                var response=new Map {{"model",Model},{"input",Prompt},{"stream",true},{"max_output_tokens",Limit},{"store",false}};
                if (effort!="") response["reasoning"]=new {effort=effort};
                return ser.Serialize(response);
            }
            if (Api == Api.Gemini) {
                var generation=new Map {{"maxOutputTokens",Limit}};
                if (effort=="none") generation["thinkingConfig"]=new {thinkingBudget=0};
                else if (effort!="") generation["thinkingConfig"]=new {thinkingLevel=effort.ToUpperInvariant()};
                return ser.Serialize(new {
                    contents = new[] {new { role = "user", parts = new[] { new { text = Prompt } }}},
                    generationConfig = generation
                });
            }
            var body = new Map {
                {"model", ModelId(Api,url,Model)}, {"stream", true}, {"messages", new [] {new {role = "user", content = Prompt}}}
            };
            if (Api==Api.Chat && effort!="") body["reasoning_effort"]=effort;
            bool modern = LimitStyle == 2 || (LimitStyle == 0 &&
                (url.Host == "api.openai.com" || Regex.IsMatch(Model, @"(^|/)(gpt-[5-9]|o[1345])", RegexOptions.IgnoreCase)));
            body[Api == Api.Chat && modern ? "max_completion_tokens" : "max_tokens"] = Limit;
            if (Api == Api.Chat && IncludeUsage) body["stream_options"] = new {include_usage = true};
            return ser.Serialize(body);
        }
    }

    internal static class Json
    {
        public static JavaScriptSerializer Create() {
            return new JavaScriptSerializer {MaxJsonLength = 4194304, RecursionLimit = 72};
        }
        public static Map Read(JavaScriptSerializer ser, string s) {
            try {
                var obj = ser.DeserializeObject(s) as Map;
                if (obj != null) return obj;
            }
            catch (ArgumentException) {}
            catch (InvalidOperationException) {}
            throw new FormatException("未收到有效的 JSON 数据，请检查接口类型和地址。");
        }
        public static object At(this Map m, string k) {
            object v;
            return m != null && m.TryGetValue(k, out v) ? v : null;
        }
        public static Map Obj(this Map m, string k) {return m.At(k) as Map;}
        public static string Str(this Map m, string k) {return m.At(k) as string ?? "";}
        public static int? Num(this Map m, string k) {
            int n;
            return int.TryParse(Convert.ToString(m.At(k), CultureInfo.InvariantCulture), out n) && n >= 0 && n < 1000000000 ? (int?)n : null;
        }
        public static IEnumerable<Map> Items(this Map m, string k) {
            var seq = m.At(k) as IEnumerable;
            return seq == null ? Enumerable.Empty<Map>() : seq.OfType<Map>();
        }
    }
}
