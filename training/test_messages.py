"""Test messages, written separately and before the practice messages were read. Never train on them."""

TEST = {
    "order": """
where is my order
Has the lamp I bought on Monday left your warehouse yet?
track parcel pls
I got a mail saying delivered but there's nothing at my door
What did I order last month? I lost the receipt
Any idea if my jacket will be here before Friday, I'm travelling
order 1042 status??
It's been two weeks and the kettle still hasn't shown up.
Did my payment go through for the shoes I bought this morning?
can u tell me which courier has my package
mera order kab tak aayega bhai
kal delivery honi thi abhi tak nahi aayi
Maine jo headphones mangaye the wo ship hue kya?
¿Dónde está mi pedido?
Compré una silla hace diez días y aún no llega
¿Ya salió el paquete con los libros?
Wann kommt mein Paket an?
Ich habe letzte Woche eine Uhr bestellt, ist die schon verschickt?
Was hatte ich im November bei euch bestellt?
the tracking page hasnt changed in 5 days
""",
    "refund": """
I want my money back
the blender stopped working after one day, please refund me
these shoes are too small, I'd like to send them back
You sent me a blue curtain and I ordered white. I don't want it anymore.
can i return the backpack i got yesterday, zip is broken
Not happy with the tea, tastes stale. Give me a refund.
The screen arrived cracked. What now? I'm not paying for that.
I changed my mind about the chair, please take it back
my kid's toy came with a missing wheel, i want the money back
How do I get back the 40 dollars I paid for this useless watch
paise wapas chahiye, headphones kharab nikle
Jacket ka size galat hai, return karna hai
kettle leak kar rahi hai refund kar do
Quiero que me devuelvan el dinero, la lámpara llegó rota
Quiero devolver los zapatos, me quedan grandes
La mochila no es como en la foto, no la quiero
Ich möchte mein Geld zurück, der Mixer ist kaputt
Die Schuhe passen nicht, ich will sie zurückschicken
Falsche Farbe geliefert, bitte erstatten
it broke. refund
""",
    "policy": """
How long do I have to return something?
do you ship to canada
Is delivery free above a certain amount?
What's your warranty on electronics?
Can I pay in instalments?
are opened items returnable
Who pays for return shipping if I just don't like a product?
Do you accept gift cards from other shops?
How many days do refunds usually take with you?
Which payment methods do you take?
return policy kya hai aapki
COD available hai kya?
Delivery charges kitne lagte hain Hyderabad ke liye?
¿Cuántos días tengo para devolver un producto?
¿Hacen envíos los domingos?
¿Los productos en oferta tienen garantía?
Wie lange kann ich Artikel zurückgeben?
Kostet der Versand etwas?
Kann man bei euch auf Rechnung kaufen?
do sale items have the same return rules as normal ones
""",
    "person": """
let me talk to a human
I don't want a bot, get me a real person
Your customer service is terrible, third time I'm writing and nobody answers
Is there a phone number where someone actually picks up?
I want to speak to your manager
agent please
This chat keeps repeating itself, connect me with staff
I'd like to file a complaint about how your colleague treated me
can someone call me back today
Nobody has replied to my emails for a week. This is no way to treat people.
kisi insaan se baat karao
aapki service bahut kharab hai, manager se baat karni hai
customer care ka number do, bot se baat nahi karni
Quiero hablar con una persona
Pésimo servicio, llevo una semana esperando que alguien me conteste
¿Me puede llamar un agente?
Ich will mit einem Menschen sprechen
Ich möchte mich über Ihren Kundendienst beschweren
Gibt es eine Telefonnummer, unter der jemand erreichbar ist?
stop the robot answers, human now
""",
    "other": """
who won the match last night
write me a poem about the sea
What's the capital of Australia?
can you fix this python error: list index out of range
hello there, how are you today
Tell me a joke
Should I invest in gold or shares?
Translate good morning into French
my head hurts, which medicine should I take
What will the weather be like tomorrow?
bhai ek joke suna do
aaj cricket match kitne baje hai
Meri physics ki homework kar do
¿Me ayudas con mi tarea de matemáticas?
¿Quién es el presidente de Francia?
Cuéntame un chiste
Wie wird das Wetter morgen?
Schreib mir ein Gedicht über den Herbst
Was ist die Wurzel aus 144?
do you believe in aliens
""",
}


def rows() -> list[tuple[str, str]]:
    return [(line, label) for label, text in TEST.items() for line in text.strip().splitlines()]


if __name__ == "__main__":
    from collections import Counter

    print(Counter(label for _, label in rows()), len({text.lower() for text, _ in rows()}))
