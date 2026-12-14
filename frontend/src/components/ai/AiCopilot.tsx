import { useState, useRef, useEffect } from 'react';
import { Send, Bot, User, Sparkles, AlertTriangle } from 'lucide-react';
import { aiApi } from '../../api/ai';
import { AiProvenance } from './AiProvenance';

interface Message {
  role: 'user' | 'assistant';
  content: string;
  time: string;
  dataTimestamp?: string | null;
  methodology?: string | null;
  limitations?: string[] | null;
  dataSources?: string[] | null;
  confidence?: 'HIGH' | 'MEDIUM' | 'LOW' | null;
  error?: boolean;
}

const SUGGESTIONS = [
  'Why is Nifty falling today?',
  'Which sectors look strong this week?',
  'Explain HDFC Bank movement',
  'Is now a good time to buy IT stocks?',
];

export function AiCopilot() {
  const [messages, setMessages] = useState<Message[]>([]);
  const [input, setInput] = useState('');
  const [loading, setLoading] = useState(false);
  const bottomRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (messages.length > 0) bottomRef.current?.scrollIntoView({ behavior: 'smooth' });
  }, [messages]);

  const send = async (text: string) => {
    if (!text.trim() || loading) return;
    const userMsg: Message = { role: 'user', content: text, time: new Date().toLocaleTimeString() };
    setMessages(prev => [...prev, userMsg]);
    setInput('');
    setLoading(true);

    try {
      const { data } = await aiApi.chat(text);
      setMessages(prev => [...prev, {
        role: 'assistant',
        content: data.rawResponse || data.summary,
        time: new Date().toLocaleTimeString(),
        dataTimestamp: data.dataTimestamp,
        methodology: data.methodology,
        limitations: data.limitations,
        dataSources: data.dataSources,
        confidence: data.confidence,
      }]);
    } catch (err: any) {
      const serverMsg = err?.response?.data?.message || err?.response?.data?.error;
      setMessages(prev => [...prev, {
        role: 'assistant',
        content: serverMsg
          ? `Unable to answer right now: ${serverMsg}`
          : 'AI Market Copilot could not reach the model provider. Verify your AI provider is running or try again shortly.',
        time: new Date().toLocaleTimeString(),
        error: true,
      }]);
    } finally {
      setLoading(false);
    }
  };

  return (
    <div className="card flex flex-col h-[600px]">
      <div className="flex items-center gap-2 mb-4 pb-4 border-b border-surface-border">
        <Sparkles size={20} className="text-brand" />
        <h2 className="font-semibold text-ink">AI Market Copilot</h2>
        <span className="ml-auto text-xs text-gray-600">Grounded market intelligence</span>
      </div>

      {/* Messages */}
      <div className="flex-1 overflow-y-auto space-y-4 pr-1">
        {messages.length === 0 && (
          <div className="text-center py-8">
            <Bot size={24} className="text-brand mx-auto mb-3 opacity-60" />
            <p className="text-gray-500 text-sm mb-4">Ask me anything about Indian markets</p>
            <div className="flex flex-wrap gap-2 justify-center">
              {SUGGESTIONS.map(s => (
                <button
                  key={s}
                  onClick={() => send(s)}
                  className="text-xs bg-surface-hover hover:bg-brand/20 border border-surface-border hover:border-brand/40 text-gray-400 hover:text-brand px-3 py-1.5 rounded-full transition-all"
                >
                  {s}
                </button>
              ))}
            </div>
          </div>
        )}

        {messages.map((m, i) => (
          <div key={i} className={`flex gap-3 ${m.role === 'user' ? 'flex-row-reverse' : ''}`}>
            <div className={`w-9 h-9 aspect-square rounded-full flex items-center justify-center shrink-0 ${
              m.role === 'user' ? 'bg-brand' : 'bg-surface-hover border border-surface-border'
            }`}>
              {m.role === 'user' ? <User size={20} aria-hidden /> : <Bot size={20} aria-hidden className="text-brand" />}
            </div>
            <div className={`max-w-[80%] rounded-xl px-4 py-3 text-sm leading-relaxed ${
              m.role === 'user'
                ? 'bg-brand/20 text-gray-200 border border-brand/30'
                : m.error
                ? 'bg-bear/10 text-gray-200 border border-bear/30'
                : 'bg-surface-hover text-gray-300 border border-surface-border'
            }`}>
              {m.error && (
                <div className="flex items-center gap-1.5 text-bear text-xs font-medium mb-1">
                  <AlertTriangle size={16} /> Request unavailable
                </div>
              )}
              <div>{m.content}</div>
              <AiProvenance data={m} maxLimitations={2} />
              <div className="text-xs text-gray-600 mt-1">{m.time}</div>
            </div>
          </div>
        ))}

        {loading && (
          <div className="flex gap-3">
            <div className="w-9 h-9 aspect-square rounded-full bg-surface-hover border border-surface-border flex items-center justify-center shrink-0">
              <Bot size={20} aria-hidden className="text-brand" />
            </div>
            <div className="bg-surface-hover border border-surface-border rounded-xl px-4 py-3">
              <div className="flex gap-1">
                {[0, 1, 2].map(i => (
                  <div key={i} className="w-1.5 h-1.5 bg-brand rounded-full animate-bounce"
                    style={{ animationDelay: `${i * 0.15}s` }} />
                ))}
              </div>
            </div>
          </div>
        )}

        <div ref={bottomRef} />
      </div>

      {/* Input */}
      <div className="mt-4 pt-4 border-t border-surface-border flex gap-2">
        <input
          value={input}
          onChange={e => setInput(e.target.value)}
          onKeyDown={e => e.key === 'Enter' && !e.shiftKey && send(input)}
          placeholder="Ask about markets, stocks, your portfolio..."
          className="flex-1 bg-surface-hover border border-surface-border rounded-lg px-4 py-2.5 text-sm text-gray-200 placeholder-gray-600 outline-none focus:border-brand/50 transition-colors"
        />
        <button
          onClick={() => send(input)}
          disabled={loading || !input.trim()}
          aria-label="Send message"
          className="btn-primary hit-target p-2.5 disabled:opacity-40 disabled:cursor-not-allowed"
        >
          <Send size={20} />
        </button>
      </div>
    </div>
  );
}
