package com.flectos.domain.drive

/**
 * Un upload del Drive interrotto.
 *
 * [riprendibile] è l'informazione che serve alla UI: se è true il tentativo
 * successivo riparte dai chunk già caricati, e va detto all'utente — «riprova» e
 * «riprova e ricarica 1,5 GB» sono due cose diverse. Se è false i chunk caricati
 * sono già stati eliminati (nessuno stato di ripresa li tiene in vita), perché
 * conservarli significherebbe consumare quota per un file che non esiste.
 */
class DriveUploadException(
    message: String,
    val riprendibile: Boolean,
) : Exception(message)
