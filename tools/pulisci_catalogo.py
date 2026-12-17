#!/usr/bin/env python3
"""Prepara il catalogo per l'app partendo da quello grezzo (Release catalogo-v1).
Uso: pulisci_catalogo.py grezzo.db.gz uscita.db.gz
- tiene Open Food Facts Italia e gli alimenti personali iniziali
- di OpenNutrition tiene solo gli alimenti base elencati sotto, col nome italiano
- toglie doppioni, valori impossibili, 0 kcal sospetti; azzera le porzioni assurde
"""
import gzip, os, re, shutil, sqlite3, sys, tempfile, unicodedata

# nome in OpenNutrition = nome mostrato nell'app
BASE = """
Boneless Skinless Chicken Breast, Raw = Petto di pollo crudo
Chicken Breast, Boneless Skinless, Cooked = Petto di pollo cotto
Grilled Chicken Breast = Petto di pollo alla griglia
Turkey Breast, Raw = Petto di tacchino crudo
Ground Beef, Raw = Manzo macinato crudo
Sirloin Steak = Bistecca di manzo (controfiletto)
Pork Loin Chop, Raw = Braciola di maiale cruda
Pork Loin Roast, Cooked = Arista di maiale cotta
Ham = Prosciutto cotto
Pink Salmon = Salmone rosa
Salmon Fillet = Filetto di salmone
Smoked Salmon = Salmone affumicato
Cod, Raw = Merluzzo crudo
Tuna Steak, Raw = Tonno fresco crudo
Shrimp, Raw = Gamberi crudi
Hard-Boiled Eggs = Uova sode
Egg Whites = Albume d'uovo
Egg Yolk = Tuorlo d'uovo
Whole Milk = Latte intero
Skim Lactose-Free Milk = Latte scremato senza lattosio
Oat Milk = Bevanda di avena
Greek Yogurt = Yogurt greco magro
Whole Milk Yogurt = Yogurt intero bianco
Low-Fat Yogurt = Yogurt magro
Whole Milk Mozzarella Cheese = Mozzarella
Buffalo Mozzarella = Mozzarella di bufala
Parmesan Cheese = Parmigiano
Whole Milk Ricotta Cheese = Ricotta
Goat Cheese = Formaggio di capra
Butter = Burro
Olive Oil = Olio di oliva
White Rice = Riso bianco cotto
Brown Rice = Riso integrale crudo
Spaghetti = Spaghetti (pasta secca)
Whole Wheat Pasta = Pasta integrale secca
White Bread = Pane bianco
Rye Bread = Pane di segale
Pita Bread = Pane pita
Rolled Oats = Fiocchi d'avena
Oat Flour = Farina di avena
Chickpea Flour = Farina di ceci
Chickpeas, Dry = Ceci secchi
Canned Chickpeas = Ceci in scatola
Lentils, Cooked = Lenticchie cotte
Red Lentils = Lenticchie rosse secche
Green Peas = Piselli
Peas, Canned = Piselli in scatola
Green Beans = Fagiolini
Potatoes = Patate
Tomatoes = Pomodori
Grape Tomatoes = Pomodorini
Tomato Sauce = Salsa di pomodoro
Tomato Paste = Concentrato di pomodoro
Carrots = Carote
Zucchini = Zucchine
Eggplant = Melanzane
Spinach = Spinaci
Broccoli = Broccoli
Cauliflower = Cavolfiore
Green Cabbage = Cavolo cappuccio
Red Cabbage = Cavolo rosso
Savoy Cabbage = Verza
Cucumber = Cetriolo
Onions = Cipolle
Bell Peppers = Peperoni
Fennel = Finocchi
Mushrooms = Funghi
Romaine Lettuce = Lattuga romana
Iceberg Lettuce = Lattuga iceberg
Green Leaf Lettuce = Insalata verde
Pumpkin = Zucca
Asparagus = Asparagi
Artichoke = Carciofi
Avocado = Avocado
Apples = Mela
Banana = Banana
Orange = Arancia
Pear = Pera
Peach = Pesca
Apricots = Albicocche
Plums = Prugne
Cherries = Ciliegie
Strawberries = Fragole
Grapes = Uva
Kiwi = Kiwi
Watermelon = Anguria
Charentais Melon = Melone
Honeydew Melon = Melone bianco
Pineapple = Ananas
Lemon = Limone
Almonds = Mandorle
Walnuts = Noci
Hazelnuts = Nocciole
Peanuts = Arachidi
Pistachios = Pistacchi
Honey = Miele
Sugar = Zucchero
"""

def norm(t):
    t = unicodedata.normalize("NFKD", t or "")
    t = "".join(c for c in t if not unicodedata.combining(c)).lower()
    return re.sub(r"[^a-z0-9]+", " ", t).strip()

src, out = sys.argv[1], sys.argv[2]
tmp = tempfile.mkdtemp()
path = os.path.join(tmp, "c.db")
with gzip.open(src, "rb") as a, open(path, "wb") as b:
    shutil.copyfileobj(a, b)
db = sqlite3.connect(path)
n = 0
for line in BASE.strip().splitlines():
    en, it = [x.strip() for x in line.split(" = ")]
    row = db.execute("select id from foods where source='opennutrition' and brand='' and name=? order by id limit 1", (en,)).fetchone()
    if not row:
        sys.exit(f"ERRORE: alimento base non trovato nel catalogo: {en}")
    db.execute("""update foods set source='base', name=?, generic_name=?, category='Alimento base',
                  search_text=?, norm_name=?, norm_brand='', quality=100, popularity=500 where id=?""",
               (it, en, f"{it} {norm(it)}", norm(it), row[0]))
    n += 1
db.execute("delete from foods where source='opennutrition'")
db.execute("""delete from foods where source<>'personal' and (kcal_100g>950
              or (kcal_100g=0 and protein_100g+carbs_100g+fat_100g>5) or length(trim(name))<2)""")
db.execute("update foods set serving_g=null where serving_g<=0 or serving_g>2000")
db.execute("""delete from foods where source='openfoodfacts_it' and id not in (
              select min(id) from foods where source='openfoodfacts_it'
              group by norm_name, norm_brand, round(kcal_100g))""")
db.execute("insert into foods_fts(foods_fts) values('rebuild')")
db.commit()
db.execute("vacuum")
for r in db.execute("select source, count(*) from foods group by 1"):
    print(*r)
db.close()
with open(path, "rb") as a, gzip.open(out, "wb", 9) as b:
    shutil.copyfileobj(a, b)
shutil.rmtree(tmp)
print(f"ok: {n} alimenti base, {os.path.getsize(out)//1_000_000} MB compressi")
