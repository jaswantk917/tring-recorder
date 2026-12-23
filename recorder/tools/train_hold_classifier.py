#!/usr/bin/env python3
"""
Trains a tiny (~4 KB) multilingual (English / Hindi / Hinglish) Hold-for-Me text classifier
that separates recorded hold loops / IVR announcements (0) from live human agents (1).

Feature pipeline (mirrored 1:1 in HoldClassifier.kt):
  - Unicode lowercase, keep letters/digits/spaces, collapse whitespace
  - Word 1-grams ("w:<tok>"), word 2-grams ("b:<t1>_<t2>")
  - Padded word character 3-grams and 4-grams ("c:<sub>")
  - FNV-1a 32-bit hash into N = 4096 buckets, L2-normalized feature vector
  - L2-regularized logistic regression -> int8 quantized binary (4,112 bytes)

Usage:
  python3 train_hold_classifier.py ../src/main/assets/hold/classifier.bin
"""

import math
import os
import random
import re
import struct
import sys

BUCKETS = 4096
MAGIC = b"HLD1"

# --- Seed corpora: diverse Indian + global customer care automated prompts vs live human openings ---

AUTOMATED_EXACT = [
    # English hold loops & queue updates
    "your call is important to us please stay on the line",
    "your call is very important to us please hold",
    "thank you for calling please stay on the line",
    "thank you for holding all our executives are busy at the moment",
    "all our customer care executives are currently busy please hold",
    "all our representatives are busy assisting other customers",
    "all agents are currently busy please wait for the next available representative",
    "please continue to hold your call will be answered shortly",
    "please remain on the line the next available agent will be with you soon",
    "you are currently caller number three in the queue",
    "your estimated wait time is five minutes",
    "your approximate waiting time is more than ten minutes",
    "we appreciate your patience please stay on the line",
    "thank you for your patience someone will be with you shortly",
    "we are experiencing higher than usual call volumes",
    "due to high call volume wait times may be longer than usual",
    "this call may be recorded for quality and training purposes",
    "please note this call is being recorded for training and quality assurance",
    "for faster resolution download our mobile app or visit our website",
    "did you know you can manage your account online twenty four seven",
    "you can also chat with us on whatsapp for instant support",
    "to request a callback instead of waiting press one",
    "if you would like a call back press two",
    "to continue holding stay on the line",
    "sorry to keep you waiting all lines are busy right now",
    "connecting you to our customer care executive please hold",
    "transferring your call to the next available advisor",
    "please hold while we transfer your call to a specialist",
    "welcome to airtel customer care",
    "welcome to jio care",
    "welcome to hdfc bank phone banking",
    "welcome to icici bank customer service",
    "welcome to sbi contact centre",
    "for english press one for hindi press two",
    "press one for prepaid press two for postpaid",
    "press nine to speak to our customer care executive",
    "press star to repeat this menu press hash to go back to the main menu",
    "to block your lost card press one",
    "invalid entry please try again",
    "we did not receive any input please try again",
    "please enter your ten digit mobile number followed by the hash key",
    "please enter your sixteen digit card number",
    "enter your otp or tpin to continue",
    "our office hours are nine am to six pm monday to saturday",
    "you have reached us outside business hours",
    "please do not share your otp cvv or pin with anyone",
    "never share your bank password or otp with anyone including bank staff",
    "your call is being transferred please stay connected",
    "stay on the line an executive will join you soon",
    "we value your time please hold on",
    "still waiting thank you for staying on hold",
    "please bear with us while we connect your call",
    # Hindi (Devanagari) hold loops & IVR
    "आपकी कॉल हमारे लिए महत्वपूर्ण है कृपया लाइन पर बने रहें",
    "हमारे सभी ग्राहक सेवा प्रतिनिधि अभी व्यस्त हैं कृपया प्रतीक्षा करें",
    "हमारे सभी प्रतिनिधि अन्य ग्राहकों की सहायता में व्यस्त हैं",
    "कृपया लाइन पर बने रहें जल्द ही हमारे प्रतिनिधि आपसे बात करेंगे",
    "आप कतार में हैं कृपया थोड़ी देर प्रतीक्षा करें",
    "आपके धैर्य के लिए धन्यवाद कृपया होल्ड पर बने रहें",
    "यह कॉल गुणवत्ता और प्रशिक्षण के लिए रिकॉर्ड की जा सकती है",
    "हिंदी के लिए एक दबाएं अंग्रेजी के लिए दो दबाएं",
    "कस्टमर केयर प्रतिनिधि से बात करने के लिए नौ दबाएं",
    "मेन मेन्यू में वापस जाने के लिए हैश दबाएं",
    "दोबारा सुनने के लिए स्टार दबाएं",
    "कृपया अपना दस अंकों का मोबाइल नंबर दर्ज करें",
    "अधिक जानकारी के लिए हमारी वेबसाइट या ऐप पर जाएं",
    "आपका कॉल ट्रांसफर किया जा रहा है कृपया प्रतीक्षा करें",
    "गलत विकल्प कृपया फिर से प्रयास करें",
    "कृपया अपना ओटीपी या पिन किसी के साथ साझा न करें",
    "एयरटेल कस्टमर केयर में आपका स्वागत है",
    "जियो केयर में आपका स्वागत है",
    "एचडीएफसी बैंक फोन बैंकिंग में आपका स्वागत है",
    "अभी कॉल की संख्या अधिक है कृपया लाइन पर बने रहें",
    "कॉल बैक के लिए एक दबाएं",
    "क्षमा करें एंट्री गलत है कृपया पुनः प्रयास करें",
    "यह संदेश दोहराने के लिए स्टार दबाएं",
    "अन्य बैंकिंग संबंधी पूछताछ के लिए हैश दबाएं",
    "पिछले मेन्यू में जाने के लिए स्टार दबाएं",
    "आपके खाते में उपलब्ध शेष राशि है",
    "आपको यह बताते हुए हमें खुशी हो रही है कि आपके क्रेडिट कार्ड पर एक प्री अप्रूव्ड लोन उपलब्ध है",
    "अधिक जानकारी के लिए एक दबाएं अपनी पूछताछ जारी रखने के लिए दो दबाएं",
    # Hinglish hold loops & IVR
    "aapki call hamare liye mahatvapurna hai kripya line par bane rahein",
    "hamare sabhi pratinidhi abhi vyast hain kripya pratiksha karein",
    "hamare sabhi customer care executive abhi busy hain please hold",
    "kripya line par bane rahein jald hi aapki baat hogi",
    "aap queue mein hain kripya thodi der intezar karein",
    "yeh call quality aur training ke liye record ki ja rahi hai",
    "hindi ke liye ek dabayein english ke liye do dabayein",
    "customer care se baat karne ke liye nau dabayein",
    "main menu ke liye hash dabayein dobara sunne ke liye star dabayein",
    "kripya apna das anko ka mobile number darj karein",
    "aapka call transfer kiya ja raha hai kripya hold karein",
    "kripya apna otp kisi ke saath share na karein",
    "adhik jankari ke liye hamare app par jayein",
]

HUMAN_EXACT = [
    # English live human agent greetings & check-ins
    "hello",
    "hello?",
    "hi there",
    "hello good morning",
    "hello good afternoon",
    "hello good evening",
    "good morning thank you for calling my name is priya how may i help you",
    "good afternoon thanks for calling hdfc bank this is rahul speaking how can i assist you",
    "hello welcome to airtel my name is amit how can i help you today",
    "hi thank you for holding my name is neha how may i assist you",
    "sorry for the wait how can i help you today",
    "thanks for waiting so patiently what can i do for you",
    "hello sir how may i help you",
    "hello ma'am how can i assist you today",
    "hello sir am i audible",
    "hello can you hear me",
    "hi can you hear me okay",
    "hello is anyone there",
    "hello anyone on the line",
    "yes sir tell me",
    "yes ma'am go ahead",
    "yeah hi how can i help",
    "hi this is rohit from support",
    "speaking with anjali from customer care how may i help",
    "my name is deepak how can i help you with your order",
    "may i know your name please",
    "can i have your registered mobile number please",
    "could you please share your order id",
    "what issue are you facing today",
    "tell me what happened with your account",
    "sorry to keep you waiting sir tell me how i can help",
    "hi there thanks for holding who am i speaking with",
    "good afternoon you are speaking with kiran",
    "hello this is support desk how can i help you",
    "hi i see you were on hold what can i help you with",
    "yes hello i can hear you",
    "hello hello can you hear me sir",
    "welcome back sorry about the hold",
    "hey how can i help you today",
    "could you confirm your full name and date of birth",
    "let me check your account details right away",
    "i am checking that for you one second",
    "okay tell me the tracking number",
    "sure i can help you cancel that",
    "what seems to be the problem with the delivery",
    # Hindi (Devanagari) live human agent openings
    "हैलो",
    "नमस्ते",
    "नमस्कार मैं राहुल बोल रहा हूँ बताइए कैसे मदद कर सकता हूँ",
    "हैलो सर नमस्ते मैं प्रिया बोल रही हूँ आपकी क्या सहायता कर सकती हूँ",
    "जी बताइए",
    "हाँ जी बोलिए",
    "जी सर कैसे मदद करूँ आपकी",
    "हैलो सर आवाज आ रही है",
    "हैलो क्या आप मुझे सुन पा रहे हैं",
    "माफ कीजिए इंतजार कराने के लिए बताइए क्या समस्या है",
    "गुड मॉर्निंग सर बताइए क्या दिक्कत आ रही है",
    "गुड आफ्टरनून मैम मैं अमित बात कर रहा हूँ",
    "आपका शुभ नाम जान सकता हूँ",
    "क्या आप अपना ऑर्डर नंबर बता सकते हैं",
    "जी मैं चेक कर रहा हूँ एक मिनट",
    "बताइए सर किस बारे में कॉल किया है",
    "हैलो कोई है लाइन पर",
    "जी नमस्कार कस्टमर केयर से नेहा बोल रही हूँ",
    "हां बताइए क्या प्रॉब्लम है",
    "इंतजार के लिए धन्यवाद सर बोलिए कैसे मदद करूँ",
    # Hinglish live human agent openings
    "hello sir boliye",
    "hello maam kaise madad kar sakta hoon",
    "namaste main rahul bol raha hoon bataiye",
    "ji bataiye kya dikkat hai",
    "haan ji boliye awaaz aa rahi hai",
    "hello sir awaaz aa rahi hai kya",
    "sorry wait karane ke liye bataiye kya problem hai",
    "good afternoon sir main priya baat kar rahi hoon",
    "aapka naam kya hai sir",
    "apna mobile number bata dijiye",
    "order id bataiye main check kar raha hoon",
    "ji sir kahiye kaise help karoon",
    "hello sun pa rahe hain aap",
    "bataiye kya issue aa raha hai",
    "haan hello boliye",
    "namaskar main support se bol raha hoon",
]

# Compositional templates to diversify phrasing, brands, names, numbers, and STT typos
BRANDS = ["airtel", "jio", "vi", "hdfc", "icici", "sbi", "axis", "kotak", "swiggy", "zomato", "amazon", "flipkart", "indigo", "air india", "uber", "ola", "paytm", "phonepe", "irctc", "act fibernet", "tata sky"]
NAMES = ["rahul", "priya", "amit", "neha", "rohit", "anjali", "deepak", "kiran", "pooja", "vikram", "sneha", "arjun", "ravi", "simran", "david", "sarah", "mike", "alex"]
WAIT_TIMES = ["two", "three", "five", "seven", "ten", "fifteen", "2", "3", "5", "8", "10"]
QUEUE_POS = ["one", "two", "three", "four", "five", "six", "2", "3", "4", "5"]

AUTO_TEMPLATES = [
    "welcome to {brand} customer care please stay on the line",
    "thank you for calling {brand} all our executives are currently busy",
    "your call to {brand} is important to us please hold",
    "all {brand} advisors are busy right now estimated wait time is {wait} minutes",
    "you are number {pos} in the queue please continue to hold",
    "your call is in queue approximate wait time {wait} minutes",
    "please hold while we connect you to a {brand} representative",
    "for faster service use the {brand} app or website",
    "this call with {brand} may be recorded for quality purposes",
    "please stay on the line your call will be answered in {wait} minutes",
    "press 1 for {brand} prepaid press 2 for postpaid press 9 for advisor",
    "for hindi press 1 for english press 2 to repeat press star",
    "{brand} कस्टमर केयर में आपका स्वागत है कृपया प्रतीक्षा करें",
    "हमारे सभी {brand} प्रतिनिधि व्यस्त हैं कृपया लाइन पर बने रहें",
    "अनुमानित प्रतीक्षा समय {wait} मिनट है कृपया होल्ड पर रहें",
    "aapki {brand} call queue mein hai kripya {wait} minute intezar karein",
    "sabhi {brand} executives busy hain kripya line par bane rahein",
]

HUMAN_TEMPLATES = [
    "hello thank you for calling {brand} my name is {name} how may i help you",
    "good morning welcome to {brand} this is {name} speaking how can i assist you",
    "good afternoon {name} here from {brand} how can i help you today",
    "hi thanks for holding my name is {name} how may i help",
    "hello sir this is {name} from {brand} support tell me how i can help",
    "hi ma'am {name} speaking sorry for the wait what can i do for you",
    "hello {name} speaking am i audible",
    "namaste main {name} bol raha hoon {brand} se bataiye kaise madad karoon",
    "hello sir main {name} baat kar rahi hoon bataiye kya issue hai",
    "नमस्ते मैं {name} बोल रहा हूँ बताइए क्या सहायता कर सकता हूँ",
    "हैलो सर मैं {name} बोल रही हूँ बताइए क्या दिक्कत है",
    "sorry for the hold sir {name} here may i know your registered number",
    "hi thanks for waiting could you tell me your name and issue",
]

# Held-out test set (never seen during training) to validate real generalization!
HELD_OUT_TESTS = [
    # Automated (0)
    ("thank you for staying on the line an advisor will be with you soon", 0),
    ("all agents are assisting other callers right now please wait", 0),
    ("you are currently seventh in queue", 0),
    ("for credit card disputes press four for lost card press five", 0),
    ("to hear these options again press zero", 0),
    ("this conversation is monitored for quality assurance", 0),
    ("visit our help center online for instant self service", 0),
    ("कृपया लाइन पर बने रहें हमारे प्रतिनिधि शीघ्र ही जुड़ेंगे", 0),
    ("सभी एजेंट अभी व्यस्त हैं आपकी कॉल कतार में है", 0),
    ("बिलिंग के लिए दो दबाएं तकनीकी सहायता के लिए तीन दबाएं", 0),
    ("kripya hold par rahein sabhi agents abhi busy hain", 0),
    ("dobara sunne ke liye star aur main menu ke liye hash dabayein", 0),
    ("estimated wait time is twelve minutes thank you for holding", 0),
    ("please do not disconnect we are connecting your call", 0),
    ("we apologize for the delay all representatives are occupied", 0),
    # Human (1)
    ("hello thanks for waiting this is sanjay how can i help", 1),
    ("good evening how may i assist you today", 1),
    ("hi there am i audible to you", 1),
    ("hello sir yes tell me what happened", 1),
    ("sorry about the long wait may i have your account number", 1),
    ("hey can you hear me hello", 1),
    ("hi my name is kavita from customer support what can i help with", 1),
    ("नमस्ते जी बताइए क्या मदद कर सकता हूँ", 1),
    "हैलो मैम आवाज आ रही है आपको".__str__() and ("हैलो मैम आवाज आ रही है आपको", 1),
    ("जी बोलिए सर किस नंबर पर दिक्कत आ रही है", 1),
    ("haan ji bataiye kya help chahiye", 1),
    ("hello main manish bol raha hoon bataiye", 1),
    ("yes i am here go ahead please", 1),
    ("could you spell your last name for me please", 1),
    ("hi welcome to support desk who am i speaking with today", 1),
]


def fnv1a_32(data: bytes) -> int:
    h = 0x811C9DC5
    for b in data:
        h ^= b
        h = (h * 0x01000193) & 0xFFFFFFFF
    return h


def normalize(text: str) -> str:
    # Keep unicode letters, digits, whitespace
    cleaned = []
    for ch in text.lower():
        if ch.isalnum() or ch.isspace():
            cleaned.append(ch)
        else:
            cleaned.append(" ")
    return " ".join("".join(cleaned).split())


def features(text: str) -> dict[int, float]:
    norm = normalize(text)
    if not norm:
        return {}
    tokens = norm.split(" ")
    counts: dict[int, float] = {}

    def add(key: str, weight: float = 1.0):
        idx = (fnv1a_32(key.encode("utf-8")) & 0x7FFFFFFF) % BUCKETS
        counts[idx] = counts.get(idx, 0.0) + weight

    for i, tok in enumerate(tokens):
        add("w:" + tok, 1.4)
        if i + 1 < len(tokens):
            add("b:" + tok + "_" + tokens[i + 1], 1.6)
        padded = "^" + tok + "$"
        n = len(padded)
        if n >= 3:
            for k in range(n - 2):
                add("c:" + padded[k : k + 3], 0.5)
        if n >= 4:
            for k in range(n - 3):
                add("c:" + padded[k : k + 4], 0.6)

    # L2 normalize
    norm2 = math.sqrt(sum(v * v for v in counts.values()))
    if norm2 > 0:
        for k in counts:
            counts[k] /= norm2
    return counts


def stt_noise(text: str, rng: random.Random) -> str:
    """Simulate real on-device SpeechRecognizer quirks: dropped filler words, partial cutoffs, merged spaces."""
    words = text.split()
    if len(words) <= 2:
        return text
    mode = rng.random()
    if mode < 0.3:
        # Drop 1 random word
        i = rng.randrange(len(words))
        words = words[:i] + words[i + 1 :]
    elif mode < 0.55 and len(words) >= 5:
        # Truncate to first 60-85% (partial STT result)
        cut = rng.randint(max(3, int(len(words) * 0.55)), len(words) - 1)
        words = words[:cut]
    elif mode < 0.75 and len(words) >= 5:
        # Tail window (mid-sentence entry)
        start = rng.randint(1, len(words) - 3)
        words = words[start:]
    return " ".join(words)


def build_dataset(seed: int = 42):
    rng = random.Random(seed)
    data = []
    for s in AUTOMATED_EXACT:
        data.append((s, 0))
        data.append((stt_noise(s, rng), 0))
    for s in HUMAN_EXACT:
        data.append((s, 1))
        data.append((stt_noise(s, rng), 1))
    for tmpl in AUTO_TEMPLATES:
        for _ in range(18):
            s = tmpl.format(
                brand=rng.choice(BRANDS),
                wait=rng.choice(WAIT_TIMES),
                pos=rng.choice(QUEUE_POS),
            )
            data.append((s, 0))
            if rng.random() < 0.5:
                data.append((stt_noise(s, rng), 0))
    for tmpl in HUMAN_TEMPLATES:
        for _ in range(24):
            s = tmpl.format(
                brand=rng.choice(BRANDS),
                name=rng.choice(NAMES),
            )
            data.append((s, 1))
            if rng.random() < 0.5:
                data.append((stt_noise(s, rng), 1))
    rng.shuffle(data)
    return data


def sigmoid(z: float) -> float:
    if z >= 0:
        ez = math.exp(-z)
        return 1.0 / (1.0 + ez)
    ez = math.exp(z)
    return ez / (1.0 + ez)


def train(data, epochs: int = 24, lr: float = 0.8, l2: float = 1e-4):
    w = [0.0] * BUCKETS
    b = 0.0
    g2 = [1e-6] * BUCKETS
    gb2 = 1e-6
    rng = random.Random(7)

    cached = [(features(text), y) for text, y in data]
    for epoch in range(epochs):
        rng.shuffle(cached)
        loss = 0.0
        for feats, y in cached:
            z = b + sum(w[i] * v for i, v in feats.items())
            p = sigmoid(z)
            err = p - y
            loss -= y * math.log(max(p, 1e-9)) + (1 - y) * math.log(max(1 - p, 1e-9))
            gb2 += err * err
            b -= lr * err / math.sqrt(gb2)
            for i, v in feats.items():
                g = err * v + l2 * w[i]
                g2[i] += g * g
                w[i] -= lr * g / math.sqrt(g2[i])
        if (epoch + 1) % 6 == 0:
            print(f"epoch {epoch + 1:2d}: avg loss = {loss / len(cached):.4f}")
    return w, b


def quantize_and_save(path: str, w: list[float], b: float):
    max_abs = max(max(abs(x) for x in w), 1e-6)
    scale = max_abs / 127.0
    q = [max(-127, min(127, int(round(x / scale)))) for x in w]
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as f:
        f.write(MAGIC)
        f.write(struct.pack("<Iff", BUCKETS, b, scale))
        f.write(struct.pack(f"<{BUCKETS}b", *q))
    return q, scale


def score_quantized(text: str, q: list[int], b: float, scale: float) -> float:
    feats = features(text)
    z = b + sum((q[i] * scale) * v for i, v in feats.items())
    return sigmoid(z)


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
        os.path.dirname(__file__), "../src/main/assets/hold/classifier.bin"
    )
    data = build_dataset()
    pos = sum(y for _, y in data)
    print(f"Dataset: {len(data)} examples ({pos} human, {len(data) - pos} automated)")
    w, b = train(data)
    q, scale = quantize_and_save(out, w, b)
    size = os.path.getsize(out)
    print(f"Saved {out} ({size} bytes, bias={b:.4f}, scale={scale:.6f})")

    # Evaluate quantized model on strictly held-out test set
    correct = 0
    for text, y in HELD_OUT_TESTS:
        p = score_quantized(text, q, b, scale)
        pred = 1 if p >= 0.5 else 0
        ok = pred == y
        correct += int(ok)
        if not ok:
            print(f"  MISS (y={y}, p={p:.3f}): {text}")
    acc = 100.0 * correct / len(HELD_OUT_TESTS)
    print(f"Held-out accuracy (int8 quantized): {correct}/{len(HELD_OUT_TESTS)} ({acc:.1f}%)")
    assert acc >= 93.0, f"Held-out accuracy too low: {acc:.1f}%"


if __name__ == "__main__":
    main()
