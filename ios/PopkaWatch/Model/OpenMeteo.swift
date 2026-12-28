// OpenMeteo.swift — the weather for the watch's cities and the city search, from Open-Meteo (free, no key): the same
// request the watch (firmware/PopkaWatch/wxfetch.h) and the C6 station make, in °C with its decimals — the watch's
// units are made from them for each answer.
import Foundation

struct CityWeather: Codable, Equatable {
  var fetched: Date
  var now: Double?
  var feels: Double?
  var code: Int
  var pressure: Double?
  var t0: Int  // the first forecast hour (UTC s)
  var hourCodes: [Int]
  var hourTemps: [Double?]
  var hourPressure: [Double?]
  var dayCodes: [Int]  // today first
  var dayMax: [Double?]
  var dayMin: [Double?]
}

struct Place: Identifiable, Hashable {
  var id: String { city.key }
  var city: WatchCity
  var area: String  // the country (and the region)
}

enum OpenMeteo {
  private struct Answer: Decodable {
    struct Now: Decodable {
      let temperature_2m: Double?
      let apparent_temperature: Double?
      let weather_code: Int?
      let pressure_msl: Double?
    }
    struct Hours: Decodable {
      let time: [Int]
      let weather_code: [Int?]
      let temperature_2m: [Double?]
      let pressure_msl: [Double?]
    }
    struct Days: Decodable {
      let weather_code: [Int?]
      let temperature_2m_max: [Double?]
      let temperature_2m_min: [Double?]
    }
    let current: Now
    let hourly: Hours
    let daily: Days
  }

  static func forecast(_ cities: [WatchCity]) async throws -> [CityWeather] {
    guard !cities.isEmpty else { return [] }
    var u = URLComponents(string: "https://api.open-meteo.com/v1/forecast")!
    u.queryItems = [
      .init(name: "latitude", value: cities.map { String(format: "%.4f", $0.lat) }.joined(separator: ",")),
      .init(name: "longitude", value: cities.map { String(format: "%.4f", $0.lon) }.joined(separator: ",")),
      .init(name: "current", value: "temperature_2m,apparent_temperature,weather_code,pressure_msl"),
      .init(name: "hourly", value: "weather_code,temperature_2m,pressure_msl"),
      .init(name: "daily", value: "weather_code,temperature_2m_max,temperature_2m_min"),
      .init(name: "timezone", value: "auto"),
      .init(name: "forecast_days", value: String(Link.days)),
      .init(name: "forecast_hours", value: String(Link.ahead)),
      .init(name: "timeformat", value: "unixtime"),
    ]
    var req = URLRequest(url: u.url!)
    req.timeoutInterval = 8
    let (data, resp) = try await URLSession.shared.data(for: req)
    guard (resp as? HTTPURLResponse)?.statusCode == 200 else { throw URLError(.badServerResponse) }
    let dec = JSONDecoder()
    let list = cities.count > 1 ? try dec.decode([Answer].self, from: data) : [try dec.decode(Answer.self, from: data)]
    let now = Date()
    return list.map { a in
      CityWeather(fetched: now, now: a.current.temperature_2m, feels: a.current.apparent_temperature,
                  code: a.current.weather_code ?? 3, pressure: a.current.pressure_msl, t0: a.hourly.time.first ?? 0,
                  hourCodes: a.hourly.weather_code.map { $0 ?? 3 }, hourTemps: a.hourly.temperature_2m,
                  hourPressure: a.hourly.pressure_msl, dayCodes: a.daily.weather_code.map { $0 ?? 3 },
                  dayMax: a.daily.temperature_2m_max, dayMin: a.daily.temperature_2m_min)
    }
  }

  private struct Found: Decodable {
    struct One: Decodable {
      let name: String
      let latitude: Double
      let longitude: Double
      let country: String?
      let admin1: String?
    }
    let results: [One]?
  }

  // Open-Meteo indexes local names under language=ru: "Пятигорск" is empty with language=en
  private static func hasCyrillic(_ s: String) -> Bool {
    s.unicodeScalars.contains { $0.value >= 0x0400 && $0.value <= 0x04FF }
  }
  private static let cyrillicLatin: [Character: String] = [
    "а": "a", "б": "b", "в": "v", "г": "g", "д": "d", "е": "e", "ё": "e", "ж": "zh", "з": "z", "и": "i", "й": "y",
    "к": "k", "л": "l", "м": "m", "н": "n", "о": "o", "п": "p", "р": "r", "с": "s", "т": "t", "у": "u", "ф": "f",
    "х": "kh", "ц": "ts", "ч": "ch", "ш": "sh", "щ": "shch", "ъ": "", "ы": "y", "ь": "", "э": "e", "ю": "yu", "я": "ya",
    "і": "i", "ї": "yi", "є": "ye", "ґ": "g", "ў": "u",
  ]
  private static func translit(_ s: String) -> String {
    var out = ""
    for ch in s {
      let lower = Character(ch.lowercased())
      if let lat = cyrillicLatin[lower] {
        out += ch.isUppercase ? String(lat.prefix(1)).uppercased() + String(lat.dropFirst()) : lat
      } else {
        out.append(ch)
      }
    }
    return out
  }
  private static func latinName(_ s: String) -> String {
    let t = hasCyrillic(s) ? translit(s) : s
    let ascii = t.unicodeScalars.filter { $0.value >= 0x20 && $0.value <= 0x7E }.map(String.init).joined()
    return String(ascii.prefix(23)).trimmingCharacters(in: .whitespaces)
  }

  static func search(_ q: String) async throws -> [Place] {
    var u = URLComponents(string: "https://geocoding-api.open-meteo.com/v1/search")!
    u.queryItems = [.init(name: "name", value: q), .init(name: "count", value: "8"),
                    .init(name: "language", value: hasCyrillic(q) ? "ru" : "en"),
                    .init(name: "format", value: "json")]
    let (data, _) = try await URLSession.shared.data(from: u.url!)
    let found = try JSONDecoder().decode(Found.self, from: data)
    return (found.results ?? []).map { r in
      let area = [r.admin1, r.country].compactMap { $0 }.filter { !$0.isEmpty && $0 != r.name }
      let name = latinName(r.name).isEmpty ? r.name : latinName(r.name)
      return Place(city: WatchCity(name: name, lat: r.latitude, lon: r.longitude), area: area.joined(separator: ", "))
    }
  }
}
