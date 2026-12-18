#!/usr/bin/env python3
"""Prepara il catalogo per l'app partendo da quello grezzo (Release catalogo-v1).
Uso: pulisci_catalogo.py grezzo.db.gz uscita.db.gz
- tiene Open Food Facts Italia e gli alimenti personali iniziali
- toglie OpenNutrition e aggiunge gli alimenti base elencati sotto, in italiano
- funziona sia sul catalogo grezzo sia su uno gia' pulito
- toglie doppioni, valori impossibili, 0 kcal sospetti; azzera le porzioni assurde
"""
import gzip, os, re, shutil, sqlite3, sys, tempfile, unicodedata

# Alimenti base (valori da OpenNutrition, ODbL), inclusi qui cosi' non dipendono dal catalogo di partenza:
# nome, nome originale, porzione g, kcal, proteine, carboidrati, grassi, zuccheri, fibre, sale
BASE = [
    ('Petto di pollo crudo', 'Boneless Skinless Chicken Breast, Raw', 113.0, 120.0, 22.5, 0.0, 2.62, 0.0, 0.0, None),
    ('Petto di pollo cotto', 'Chicken Breast, Boneless Skinless, Cooked', 85.0, 151.0, 30.54, 0.0, 3.17, 0.0, 0.0, None),
    ('Petto di pollo alla griglia', 'Grilled Chicken Breast', 170.0, 164.71, 31.18, 0.59, 4.12, 0.59, 0.0, None),
    ('Petto di tacchino crudo', 'Turkey Breast, Raw', 85.0, 113.0, 23.5, 0.0, 1.67, 0.0, 0.0, None),
    ('Manzo macinato crudo', 'Ground Beef, Raw', 113.0, 250.0, 17.4, 0.0, 19.7, 0.0, 0.0, None),
    ('Bistecca di manzo (controfiletto)', 'Sirloin Steak', 144.0, 195.14, 29.86, 0.0, 8.33, 0.0, 0.0, None),
    ('Braciola di maiale cruda', 'Pork Loin Chop, Raw', 113.0, 136.95, 22.4, 0.0, 5.2, 0.0, 0.0, None),
    ('Arista di maiale cotta', 'Pork Loin Roast, Cooked', 113.0, 209.0, 28.6, 0.0, 9.63, 0.0, 0.0, None),
    ('Prosciutto cotto', 'Ham', 57.0, 136.0, 15.8, 4.65, 5.6, 1.41, 0.0, None),
    ('Salmone rosa', 'Pink Salmon', 85.0, 127.0, 20.5, 0.0, 4.4, 0.0, 0.0, None),
    ('Filetto di salmone', 'Salmon Fillet', 113.0, 185.84, 20.35, 0.0, 10.62, 0.0, 0.0, None),
    ('Salmone affumicato', 'Smoked Salmon', 85.0, 117.0, 18.3, 0.0, 4.32, 0.0, 0.0, None),
    ('Merluzzo crudo', 'Cod, Raw', 85.0, 82.0, 17.8, 0.0, 0.67, 0.0, 0.0, None),
    ('Tonno fresco crudo', 'Tuna Steak, Raw', 113.4, 109.0, 24.4, 0.0, 0.49, 0.0, 0.0, None),
    ('Gamberi crudi', 'Shrimp, Raw', 85.0, 85.0, 20.1, 0.0, 0.51, 0.0, 0.0, None),
    ('Uova sode', 'Hard-Boiled Eggs', 50.0, 144.0, 12.3, 1.22, 10.0, 0.73, 0.0, None),
    ("Albume d'uovo", 'Egg Whites', 33.0, 48.85, 10.7, 0.9, 0.0, 0.9, 0.0, None),
    ("Tuorlo d'uovo", 'Egg Yolk', 18.0, 322.0, 15.9, 3.59, 26.5, 0.56, 0.0, None),
    ('Latte intero', 'Whole Milk', None, 63.0, 3.3, 4.7, 3.4, 4.75, 0.0, None),
    ('Latte scremato senza lattosio', 'Skim Lactose-Free Milk', None, 34.0, 3.4, 5.0, 0.1, 5.0, 0.0, None),
    ('Bevanda di avena', 'Oat Milk', None, 48.3, 0.8, 5.1, 2.75, 2.32, 0.0, None),
    ('Yogurt greco magro', 'Greek Yogurt', 170.0, 61.0, 10.3, 3.64, 0.37, 3.27, 0.0, None),
    ('Yogurt intero bianco', 'Whole Milk Yogurt', 245.0, 67.0, 3.7, 4.34, 3.78, 4.13, 0.0, None),
    ('Yogurt magro', 'Low-Fat Yogurt', 170.0, 75.0, 4.8, 12.0, 0.8, 12.0, 0.0, None),
    ('Mozzarella', 'Whole Milk Mozzarella Cheese', 28.0, 299.0, 22.2, 2.4, 22.1, 0.0, 0.0, None),
    ('Mozzarella di bufala', 'Buffalo Mozzarella', 28.0, 300.0, 20.0, 2.0, 22.0, 1.0, 0.0, None),
    ('Parmigiano', 'Parmesan Cheese', 28.0, 392.0, 35.8, 3.22, 25.4, 0.11, 0.0, None),
    ('Ricotta', 'Whole Milk Ricotta Cheese', 120.0, 160.0, 8.9, 5.7, 11.4, 0.27, 0.0, None),
    ('Formaggio di capra', 'Goat Cheese', 28.0, 264.0, 18.52, 0.0, 21.08, 0.0, 0.0, None),
    ('Burro', 'Butter', 14.0, 717.0, 0.85, 0.06, 81.1, 0.06, 0.0, None),
    ('Olio di oliva', 'Olive Oil', 14.0, 884.0, 0.0, 0.0, 100.0, 0.0, 0.0, None),
    ('Riso bianco cotto', 'White Rice', 378.0, 81.48, 1.72, 18.25, 0.19, 0.03, 0.26, None),
    ('Riso integrale crudo', 'Brown Rice', 45.0, 365.0, 7.8, 76.4, 2.95, 0.6, 3.5, None),
    ('Spaghetti (pasta secca)', 'Spaghetti', 56.0, 367.0, 13.5, 71.7, 2.16, 1.3, 4.2, None),
    ('Pasta integrale secca', 'Whole Wheat Pasta', 56.0, 352.0, 13.9, 73.4, 2.93, 2.74, 9.2, None),
    ('Pane bianco', 'White Bread', 30.0, 261.0, 9.14, 49.21, 2.66, 7.62, 3.3, None),
    ('Pane di segale', 'Rye Bread', 40.0, 255.0, 8.77, 48.54, 2.65, 3.57, 5.0, None),
    ('Pane pita', 'Pita Bread', 110.0, 236.36, 6.36, 43.64, 4.45, 2.27, 2.73, None),
    ("Fiocchi d'avena", 'Rolled Oats', 40.0, 371.0, 13.2, 68.2, 6.9, 1.03, 10.4, None),
    ('Farina di avena', 'Oat Flour', 40.0, 391.0, 14.0, 67.9, 7.42, 1.2, 9.9, None),
    ('Farina di ceci', 'Chickpea Flour', 30.0, 387.0, 22.4, 57.8, 6.69, 10.8, 10.8, None),
    ('Ceci secchi', 'Chickpeas, Dry', 50.0, 337.95, 18.8, 62.4, 6.0, 3.1, 21.0, None),
    ('Ceci in scatola', 'Canned Chickpeas', 125.0, 139.0, 7.05, 22.5, 2.77, 4.01, 6.4, None),
    ('Lenticchie cotte', 'Lentils, Cooked', 198.0, 116.0, 9.02, 20.1, 0.38, 1.8, 7.9, None),
    ('Lenticchie rosse secche', 'Red Lentils', 50.0, 340.0, 23.1, 57.3, 2.0, 2.4, 14.3, None),
    ('Piselli', 'Green Peas', 160.0, 75.6, 5.64, 12.46, 0.48, 4.76, 5.58, None),
    ('Piselli in scatola', 'Peas, Canned', 80.0, 58.0, 3.01, 10.6, 0.48, 3.2, 3.3, None),
    ('Fagiolini', 'Green Beans', 125.0, 32.0, 1.9, 7.0, 0.17, 2.7, 2.9, None),
    ('Patate', 'Potatoes', 150.0, 77.0, 2.0, 17.4, 0.09, 0.95, 1.7, None),
    ('Pomodori', 'Tomatoes', 123.0, 18.8, 0.77, 4.0, 0.2, 2.8, 1.4, None),
    ('Pomodorini', 'Grape Tomatoes', 150.0, 27.0, 0.83, 5.51, 0.63, 3.41, 2.1, None),
    ('Salsa di pomodoro', 'Tomato Sauce', None, 24.0, 1.2, 5.31, 0.3, 3.56, 1.5, None),
    ('Concentrato di pomodoro', 'Tomato Paste', 16.0, 82.0, 4.32, 18.9, 0.47, 12.2, 4.1, None),
    ('Carote', 'Carrots', 61.0, 41.0, 0.93, 9.7, 0.3, 4.41, 2.9, None),
    ('Zucchine', 'Zucchini', 124.0, 17.0, 1.21, 3.11, 0.32, 2.5, 1.0, None),
    ('Melanzane', 'Eggplant', 82.0, 25.0, 1.0, 5.9, 0.18, 3.5, 3.0, None),
    ('Spinaci', 'Spinach', 30.0, 23.5, 2.8, 3.49, 0.46, 0.32, 2.1, None),
    ('Broccoli', 'Broccoli', 91.0, 34.0, 2.8, 6.5, 0.37, 1.7, 2.5, None),
    ('Cavolfiore', 'Cauliflower', 107.0, 26.0, 2.0, 4.7, 0.28, 1.9, 2.0, None),
    ('Cavolo cappuccio', 'Green Cabbage', 89.0, 31.4, 0.96, 6.38, 0.23, 3.2, 2.5, None),
    ('Cavolo rosso', 'Red Cabbage', 89.0, 31.0, 1.43, 7.37, 0.16, 3.83, 2.1, None),
    ('Verza', 'Savoy Cabbage', 80.0, 27.0, 2.0, 6.1, 0.1, 2.3, 3.1, None),
    ('Cetriolo', 'Cucumber', 104.0, 15.0, 0.7, 2.8, 0.11, 1.6, 0.8, None),
    ('Cipolle', 'Onions', 110.0, 41.0, 1.13, 9.66, 0.1, 4.61, 1.77, None),
    ('Peperoni', 'Bell Peppers', 120.0, 29.2, 0.83, 6.18, 0.13, 5.15, 1.03, None),
    ('Finocchi', 'Fennel', 87.0, 31.0, 1.24, 7.3, 0.2, 3.93, 3.1, None),
    ('Funghi', 'Mushrooms', 70.0, 22.0, 2.8, 3.3, 0.31, 2.0, 1.2, None),
    ('Lattuga romana', 'Romaine Lettuce', 47.0, 17.0, 1.23, 3.29, 0.3, 1.19, 2.1, None),
    ('Lattuga iceberg', 'Iceberg Lettuce', 72.0, 15.0, 0.9, 3.0, 0.1, 2.0, 1.1, None),
    ('Insalata verde', 'Green Leaf Lettuce', 36.0, 18.5, 1.23, 3.47, 0.15, 0.78, 1.3, None),
    ('Zucca', 'Pumpkin', 120.0, 26.0, 1.0, 6.5, 0.1, 2.76, 1.1, None),
    ('Asparagi', 'Asparagus', 90.0, 20.0, 2.2, 3.88, 0.12, 1.88, 2.1, None),
    ('Carciofi', 'Artichoke', 128.0, 47.0, 3.3, 10.5, 0.15, 1.0, 5.4, None),
    ('Avocado', 'Avocado', 68.0, 153.0, 1.8, 8.5, 14.4, 0.66, 6.6, None),
    ('Mela', 'Apples', 182.0, 52.0, 0.26, 13.8, 0.17, 10.4, 2.4, None),
    ('Banana', 'Banana', 118.0, 89.0, 1.09, 22.8, 0.33, 12.2, 2.6, None),
    ('Arancia', 'Orange', 130.0, 48.0, 0.9, 11.3, 0.12, 8.6, 2.0, None),
    ('Pera', 'Pear', 178.0, 57.0, 0.36, 15.2, 0.14, 9.75, 3.1, None),
    ('Pesca', 'Peach', 150.0, 39.0, 0.91, 9.54, 0.25, 8.39, 1.5, None),
    ('Albicocche', 'Apricots', 35.0, 48.0, 1.0, 10.0, 0.39, 7.8, 1.8, None),
    ('Prugne', 'Plums', 66.0, 46.0, 0.7, 11.4, 0.28, 9.92, 1.67, None),
    ('Ciliegie', 'Cherries', 154.0, 63.0, 1.06, 16.0, 0.2, 12.8, 2.1, None),
    ('Fragole', 'Strawberries', 150.0, 33.0, 0.68, 7.8, 0.32, 4.9, 2.0, None),
    ('Uva', 'Grapes', 151.0, 68.0, 0.63, 16.8, 0.23, 16.0, 0.9, None),
    ('Kiwi', 'Kiwi', 76.0, 59.0, 1.08, 12.9, 0.62, 8.78, 3.0, None),
    ('Anguria', 'Watermelon', 152.0, 31.3, 0.66, 7.73, 0.1, 6.73, 0.43, None),
    ('Melone', 'Charentais Melon', 177.0, 34.0, 0.8, 8.2, 0.2, 7.9, 0.9, None),
    ('Melone bianco', 'Honeydew Melon', 177.0, 36.0, 0.54, 9.09, 0.14, 7.6, 0.8, None),
    ('Ananas', 'Pineapple', 165.0, 50.0, 0.54, 13.1, 0.12, 9.85, 1.4, None),
    ('Limone', 'Lemon', 65.0, 44.69, 0.5, 5.1, 1.1, 3.11, 1.2, None),
    ('Mandorle', 'Almonds', 28.35, 601.0, 21.6, 20.0, 51.0, 5.45, 11.3, None),
    ('Noci', 'Walnuts', 28.35, 654.0, 15.0, 13.7, 68.0, 2.66, 6.5, None),
    ('Nocciole', 'Hazelnuts', 28.0, 635.0, 14.4, 16.7, 58.6, 4.4, 9.5, None),
    ('Arachidi', 'Peanuts', 28.0, 567.0, 25.8, 16.1, 49.2, 4.72, 8.5, None),
    ('Pistacchi', 'Pistachios', 28.0, 580.0, 20.3, 27.5, 47.0, 7.0, 10.0, None),
    ('Miele', 'Honey', 21.0, 304.0, 0.3, 82.4, 0.0, 82.1, 0.2, None),
    ('Zucchero', 'Sugar', 4.0, 400.0, 0.0, 100.0, 0.0, 100.0, 0.0, None),
]

# Prodotti con codice a barre assenti/incompleti in Open Food Facts
# (le acque a 0 kcal vengono perse nella costruzione catalogo).
# barcode, nome, marca, porzione g/ml, kcal, proteine, carboidrati, grassi
EXTRA_BARCODE = [
    ('8006789010225', 'Acqua minerale naturale Santo Stefano', 'Santo Stefano', 500.0, 0.0, 0.0, 0.0, 0.0),
    (None, 'Acqua minerale naturale', '', 500.0, 0.0, 0.0, 0.0, 0.0),
]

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
db.execute("delete from foods where source in ('opennutrition', 'base')")
for it, en, *valori in BASE:
    db.execute("""insert into foods(source, name, brand, generic_name, category, serving_g, kcal_100g, protein_100g,
                  carbs_100g, fat_100g, sugars_100g, fiber_100g, salt_100g, quality, popularity, search_text, norm_name, norm_brand)
                  values('base', ?, '', ?, 'Alimento base', ?, ?, ?, ?, ?, ?, ?, ?, 100, 500, ?, ?, '')""",
               (it, en, *valori, f"{it} {norm(it)}", norm(it)))
for bc, nome, marca, porz, kcal, prot, carb, grassi in EXTRA_BARCODE:
    if bc:
        db.execute("delete from foods where barcode=?", (bc,))
    db.execute("""insert into foods(barcode, source, name, brand, generic_name, category, serving_g, kcal_100g, protein_100g,
                  carbs_100g, fat_100g, sugars_100g, fiber_100g, salt_100g, quality, popularity, search_text, norm_name, norm_brand)
                  values(?, 'base', ?, ?, ?, 'Bevande', ?, ?, ?, ?, ?, 0, 0, 0, 100, 600, ?, ?, ?)""",
               (bc, nome, marca, nome, porz, kcal, prot, carb, grassi,
                f"{nome} {marca} acqua minerale naturale bottiglia", norm(nome), norm(marca)))
n = len(BASE)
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
