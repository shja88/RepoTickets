package com.just4apps.tickets.shared.database


const val INT = "int"
const val LONG = "long"
const val FLOAT = "float"
const val DOUBLE = "double"
const val BOOL = "bool"
const val CHAR = "char"
const val STRING = "string"
const val JSON_OBJ = "object"
const val JSON_ARR = "array"

class KeyValueDto(var columnKey: String, var columnValue: String, var columnValueType: String)